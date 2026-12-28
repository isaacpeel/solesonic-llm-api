package com.solesonic.service.image;

import com.solesonic.model.image.MediaOrientation;
import com.solesonic.exception.image.ImageGenerationException;
import com.solesonic.model.chat.attachment.ChatAttachment;
import com.solesonic.model.image.GeneratedImageBytes;
import com.solesonic.model.image.GeneratedImageSummary;
import com.solesonic.model.image.ImageGenerationEvent;
import com.solesonic.model.image.ImageGenerationFailure;
import com.solesonic.model.image.ImageGenerationProgress;
import com.solesonic.model.image.ImageGenerationMetadata;
import com.solesonic.model.image.PreviousImage;
import com.solesonic.model.image.ReferenceImage;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.service.llm.UserLlmKeyService;
import com.solesonic.service.user.UserProfileService;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static com.solesonic.model.image.MediaOrientation.LANDSCAPE;
import static com.solesonic.model.image.ImageGenerationErrorCode.GENERATION_TIMEOUT;
import static com.solesonic.model.image.ImageGenerationErrorCode.INTERNAL;
import static com.solesonic.model.image.ImageGenerationErrorCode.INVALID_PROMPT;
import static com.solesonic.model.image.ImageGenerationErrorCode.INVALID_REFERENCE_IMAGE;
import static com.solesonic.model.image.ImageGenerationErrorCode.RATE_LIMITED;

/**
 * Generates an image through LiteLLM on the user's own model key, and stores it.
 * <p>
 * Three things this class owns that the image service does not:
 * <ul>
 *     <li><strong>Identity.</strong> Every call carries the caller's key, so which users may make
 *     images is LiteLLM's per-key model allowlist.</li>
 *     <li><strong>Admission control.</strong> The image service has one GPU and no admission control
 *     of its own. This bounds how many generations the API has in flight at once.</li>
 *     <li><strong>Reference resolution.</strong> Explicit generation refuses any reference it cannot
 *     use; chat skips it and carries on.</li>
 * </ul>
 */
@Service
public class ImageGenerationService {
    private static final Logger log = LoggerFactory.getLogger(ImageGenerationService.class);

    /**
     * Added to the admission wait and the read timeout so that a generation the HTTP client times out
     * reports its own {@code GENERATION_TIMEOUT} rather than tripping this guard first.
     */
    private static final Duration DEADLINE_MARGIN = Duration.ofSeconds(30);

    private static final Duration PROGRESS_JOIN_TIMEOUT = Duration.ofSeconds(3);

    private final LiteLlmImageClient liteLlmImageClient;
    private final GeneratedImageService generatedImageService;
    private final ReferenceImageResolver referenceImageResolver;
    private final UserLlmKeyService userLlmKeyService;
    private final UserProfileService userProfileService;
    private final Semaphore inFlightGenerations;
    private final Duration admissionTimeout;
    private final Duration streamDeadline;
    private final int maxReferenceImages;
    private final ImageProgressClient imageProgressClient;
    private final Duration progressPollInterval;

    public ImageGenerationService(LiteLlmImageClient liteLlmImageClient,
                                  GeneratedImageService generatedImageService,
                                  ReferenceImageResolver referenceImageResolver,
                                  UserLlmKeyService userLlmKeyService,
                                  UserProfileService userProfileService,
                                  @Value("${solesonic.llm.image.max-concurrent}") int maxConcurrent,
                                  @Value("${solesonic.llm.image.admission-timeout}") Duration admissionTimeout,
                                  @Value("${solesonic.llm.image.read-timeout}") Duration readTimeout,
                                  @Value("${solesonic.llm.image.max-reference-images}") int maxReferenceImages,
                                  ImageProgressClient imageProgressClient,
                                  @Value("${solesonic.llm.image.progress-poll-interval:PT1S}") Duration progressPollInterval) {
        this.liteLlmImageClient = liteLlmImageClient;
        this.generatedImageService = generatedImageService;
        this.referenceImageResolver = referenceImageResolver;
        this.userLlmKeyService = userLlmKeyService;
        this.userProfileService = userProfileService;
        this.inFlightGenerations = new Semaphore(maxConcurrent, true);
        this.admissionTimeout = admissionTimeout;
        this.streamDeadline = admissionTimeout.plus(readTimeout).plus(DEADLINE_MARGIN);
        this.maxReferenceImages = maxReferenceImages;
        this.imageProgressClient = imageProgressClient;
        this.progressPollInterval = progressPollInterval;

        log.info("Image generation admits {} concurrent generation(s), waiting up to {} beyond that",
                maxConcurrent, admissionTimeout);
    }

    /**
     * Generates an image and streams its progress frames, then its terminal frame.
     * <p>
     * The key is looked up here, on the request thread, so a user without one is refused with a
     * status before the response is committed. The generation itself runs detached from the returned
     * stream: a client that disconnects stops receiving, but the image is still generated and stored.
     * <p>
     * The deadline is absolute: progress frames do not extend it.
     */
    public Flux<ImageGenerationEvent> stream(String prompt, List<UUID> referenceAttachmentIds, UUID userId) {
        LlmApiKey llmApiKey = userLlmKeyService.requireKey(userId);

        return Flux.defer(() -> {
            Sinks.Many<ImageGenerationEvent> frames = Sinks.many().unicast().onBackpressureBuffer();

            Thread.ofVirtual().name("image-generation").start(() -> {
                try {
                    frames.tryEmitNext(outcome(prompt, referenceAttachmentIds, userId, llmApiKey, frames::tryEmitNext));
                } catch (RuntimeException runtimeException) {
                    log.error("Unmapped image generation failure", runtimeException);
                    frames.tryEmitNext(new ImageGenerationFailure(INTERNAL, INTERNAL.userMessage()));
                } finally {
                    frames.tryEmitComplete();
                }
            });

            Mono<ImageGenerationEvent> deadline = Mono.delay(streamDeadline).map(_ -> {
                log.error("Image generation produced nothing within {}; ending the stream", streamDeadline);

                return new ImageGenerationFailure(GENERATION_TIMEOUT, GENERATION_TIMEOUT.userMessage());
            });

            return frames.asFlux()
                    .mergeWith(deadline)
                    .takeUntil(ImageGenerationService::isTerminal);
        });
    }

    private static boolean isTerminal(ImageGenerationEvent imageGenerationEvent) {
        return !(imageGenerationEvent instanceof ImageGenerationProgress);
    }

    /**
     * The non-streaming variant, for scripts and tests. Throws {@link ImageGenerationException} rather
     * than emitting a failure frame.
     */
    public GeneratedImageSummary generate(String prompt, List<UUID> referenceAttachmentIds, UUID userId) {
        String trimmedPrompt = requirePrompt(prompt);
        LlmApiKey llmApiKey = userLlmKeyService.requireKey(userId);

        return generate(trimmedPrompt, trimmedPrompt, null, strictReferences(referenceAttachmentIds, userId), null, userId, null, llmApiKey, null);
    }

    /**
     * Generation the chat model or {@code /generate_image} asked for, stored against the chat. An
     * attachment that cannot be used is skipped rather than failing the turn, and at most the
     * service's limit is sent.
     *
     * @param changePreviousImage whether this changes the chat's latest image, which is then sent ahead of the
     *                            attachments. With no earlier image it is an ordinary generation
     * @param orientation         the shape asked for, or null when none was: a new image is then landscape, and one
     *                            made from an image keeps that image's shape
     * @param userMessage         the user's message as typed, or null; sent with a change to an earlier image
     *                            ({@link #withRequestedChange}), but not stored as the image's prompt
     */
    public GeneratedImageSummary generateInChat(String prompt, List<UUID> referenceAttachmentIds, boolean changePreviousImage,
                                                @Nullable MediaOrientation orientation, String userMessage, UUID userId, UUID chatId,
                                                Consumer<ImageGenerationProgress> onProgress) {
        String trimmedPrompt = requirePrompt(prompt);
        LlmApiKey llmApiKey = userLlmKeyService.requireKey(userId);

        PreviousImage previousImage = changePreviousImage && chatId != null
                ? generatedImageService.previousInChat(chatId).orElse(null)
                : null;

        if (changePreviousImage) {
            log.info("Changing previous image {} of chat {}", previousImage == null ? "(none found)" : previousImage.imageId(), chatId);
        }

        int attachmentLimit = previousImage == null ? maxReferenceImages : maxReferenceImages - 1;

        String sentPrompt = previousImage == null ? trimmedPrompt : withRequestedChange(trimmedPrompt, userMessage);

        return generate(trimmedPrompt, sentPrompt, orientation, lenientReferences(referenceAttachmentIds, userId, attachmentLimit), previousImage,
                userId, chatId, llmApiKey, onProgress);
    }

    /**
     * The model's prompt followed by the user's own words. The model may describe the image as it already is and leave
     * the change out (2026-12-26: "Give it tinted Windows" became "A red pickup truck"), and then nothing changes. Its
     * prompt is kept because the words alone can lean on the conversation, as "yes, do that" does.
     */
    static String withRequestedChange(String prompt, String userMessage) {
        String requestedChange = StringUtils.trimToNull(userMessage);

        if (requestedChange == null || Strings.CI.contains(prompt, requestedChange)) {
            return prompt;
        }

        return prompt + System.lineSeparator() + "Requested change: " + requestedChange;
    }

    private ImageGenerationEvent outcome(String prompt, List<UUID> referenceAttachmentIds, UUID userId, LlmApiKey llmApiKey,
                                         Consumer<ImageGenerationProgress> onProgress) {
        try {
            String trimmedPrompt = requirePrompt(prompt);

            return generate(trimmedPrompt, trimmedPrompt, null, strictReferences(referenceAttachmentIds, userId), null, userId, null, llmApiKey,
                    onProgress);
        } catch (ImageGenerationException imageGenerationException) {
            return new ImageGenerationFailure(imageGenerationException.getErrorCode(), imageGenerationException.getMessage());
        } catch (RuntimeException runtimeException) {
            log.error("Unmapped image generation failure", runtimeException);

            return new ImageGenerationFailure(INTERNAL, INTERNAL.userMessage());
        }
    }

    /**
     * @param prompt     stored with the image
     * @param sentPrompt what the image service is asked for
     */
    private GeneratedImageSummary generate(String prompt,
                                           String sentPrompt,
                                           @Nullable MediaOrientation orientation,
                                           List<ChatAttachment> attachments,
                                           PreviousImage previousImage,
                                           UUID userId,
                                           UUID chatId,
                                           LlmApiKey llmApiKey,
                                           Consumer<ImageGenerationProgress> onProgress) {
        List<ReferenceImage> references = new ArrayList<>(attachments);

        if (previousImage != null) {
            references.addFirst(previousImage);
        }

        admit(onProgress);

        try {
            long started = System.nanoTime();

            log.info("Generating an image for user {} with {} reference image(s)", userId, references.size());

            String archiveUser = archiveUser(userId);

            GeneratedImageBytes generatedImageBytes = withProgress(archiveUser, sentPrompt, onProgress, () -> references.isEmpty()
                    ? liteLlmImageClient.generate(sentPrompt, (orientation == null ? LANDSCAPE : orientation).imageSize(), llmApiKey, archiveUser)
                    : liteLlmImageClient.edit(sentPrompt, references, editSize(references.getFirst(), orientation), llmApiKey, archiveUser));

            report(onProgress, new ImageGenerationProgress(ImageGenerationProgress.SAVING, 99, "Saving the image"));

            double elapsedSeconds = (System.nanoTime() - started) / 1_000_000_000.0;

            ImageGenerationMetadata imageGenerationMetadata = new ImageGenerationMetadata(generatedImageBytes.model(),
                    null, generatedImageBytes.width(), generatedImageBytes.height(), null, elapsedSeconds,
                    previousImage == null ? null : previousImage.imageId());

            return generatedImageService.store(userId, chatId, prompt, generatedImageBytes.imageData(),
                    generatedImageBytes.contentType(), imageGenerationMetadata,
                    attachments.stream().map(ChatAttachment::getId).toList());
        } finally {
            inFlightGenerations.release();
        }
    }

    /**
     * The size to redraw an image at, or null to keep its own: only a shape it does not already have needs one.
     */
    private static @Nullable String editSize(ReferenceImage referenceImage, @Nullable MediaOrientation orientation) {
        if (orientation == null || MediaOrientation.ofImage(referenceImage.getFileData()).filter(orientation::equals).isPresent()) {
            return null;
        }

        return orientation.imageSize();
    }

    private static String requirePrompt(String prompt) {
        String trimmedPrompt = StringUtils.trimToNull(prompt);

        if (trimmedPrompt == null) {
            throw new ImageGenerationException(INVALID_PROMPT, INVALID_PROMPT.userMessage());
        }

        return trimmedPrompt;
    }

    /**
     * An explicit request for references is a request, not a hint: generating without them would hand
     * back an image the caller did not ask for. So every id must be the caller's own usable image.
     */
    private List<ChatAttachment> strictReferences(List<UUID> referenceAttachmentIds, UUID userId) {
        if (referenceAttachmentIds == null || referenceAttachmentIds.isEmpty()) {
            return List.of();
        }

        List<UUID> requested = List.copyOf(new LinkedHashSet<>(referenceAttachmentIds));

        if (requested.size() > maxReferenceImages) {
            throw new ImageGenerationException(INVALID_REFERENCE_IMAGE,
                    "At most %d reference images are accepted.".formatted(maxReferenceImages));
        }

        List<ChatAttachment> attachments = referenceImageResolver.usableAttachments(userId, requested);

        if (attachments.size() != requested.size()) {
            log.warn("Refusing image generation: {} of {} reference attachment(s) are not usable images of user {}",
                    requested.size() - attachments.size(), requested.size(), userId);

            throw new ImageGenerationException(INVALID_REFERENCE_IMAGE, INVALID_REFERENCE_IMAGE.userMessage());
        }

        return attachments;
    }

    private List<ChatAttachment> lenientReferences(List<UUID> referenceAttachmentIds, UUID userId, int limit) {
        List<ChatAttachment> attachments = referenceImageResolver.usableAttachments(userId, referenceAttachmentIds);

        if (attachments.size() > limit) {
            log.info("{} usable image attachment(s) but there is room for {}; sending the first {}",
                    attachments.size(), limit, limit);

            return attachments.subList(0, limit);
        }

        return attachments;
    }

    /**
     * Past the bound a caller waits, and past the wait it is told to retry — far better than letting
     * user load pile up against a single GPU working through a queue anyway.
     */
    private void admit(Consumer<ImageGenerationProgress> onProgress) {
        if (inFlightGenerations.tryAcquire()) {
            return;
        }

        report(onProgress, new ImageGenerationProgress(ImageGenerationProgress.WAITING, 0,
                "Waiting for another image to finish"));

        boolean admitted;

        try {
            admitted = inFlightGenerations.tryAcquire(admissionTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interruptedException) {
            Thread.currentThread().interrupt();

            throw new ImageGenerationException(INTERNAL, INTERNAL.userMessage(), interruptedException);
        }

        if (!admitted) {
            log.warn("Refusing image generation: no capacity after waiting {}, {} caller(s) queued",
                    admissionTimeout, inFlightGenerations.getQueueLength());

            throw new ImageGenerationException(RATE_LIMITED, RATE_LIMITED.userMessage());
        }
    }

    /**
     * Runs the call while polling the image service for its progress, reporting each change. The
     * poller is stopped and joined before this returns, so no progress frame can follow the
     * terminal frame.
     */
    private <T> T withProgress(String archiveUser, String prompt, Consumer<ImageGenerationProgress> onProgress, Supplier<T> call) {
        if (onProgress == null || !imageProgressClient.isEnabled()) {
            return call.get();
        }

        AtomicBoolean finished = new AtomicBoolean();

        Thread poller = Thread.ofVirtual().name("image-progress").start(() -> {
            ImageGenerationProgress lastReported = null;

            while (!finished.get()) {
                try {
                    Thread.sleep(progressPollInterval);
                } catch (InterruptedException interruptedException) {
                    return;
                }

                ImageGenerationProgress imageGenerationProgress = imageProgressClient.read(archiveUser, prompt).orElse(null);

                if (imageGenerationProgress != null && !imageGenerationProgress.equals(lastReported) && !finished.get()) {
                    lastReported = imageGenerationProgress;
                    report(onProgress, imageGenerationProgress);
                }
            }
        });

        try {
            return call.get();
        } finally {
            finished.set(true);
            poller.interrupt();

            try {
                poller.join(PROGRESS_JOIN_TIMEOUT);
            } catch (InterruptedException interruptedException) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void report(Consumer<ImageGenerationProgress> onProgress, ImageGenerationProgress imageGenerationProgress) {
        if (onProgress == null) {
            return;
        }

        try {
            onProgress.accept(imageGenerationProgress);
        } catch (RuntimeException runtimeException) {
            log.debug("Could not report image progress: {}", runtimeException.getMessage());
        }
    }

    /**
     * Who the image service files the image under in its audit archive: the username recorded from
     * the user's token, or the user id when no profile or username has been recorded.
     */
    private String archiveUser(UUID userId) {
        return userProfileService.username(userId)
                .filter(username -> !username.isBlank())
                .orElse(userId.toString());
    }
}
