package com.solesonic.service.video;

import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import com.solesonic.model.image.MediaOrientation;
import com.solesonic.exception.video.VideoGenerationException;
import com.solesonic.model.chat.attachment.ChatAttachment;
import com.solesonic.model.chat.history.ChatMessage;
import com.solesonic.repository.chat.ChatMessageRepository;
import com.solesonic.repository.chat.ChatRepository;
import com.solesonic.model.image.GeneratedImage;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.video.GeneratedVideo;
import com.solesonic.model.video.GeneratedVideoSummary;
import com.solesonic.repository.image.GeneratedImageRepository;
import com.solesonic.service.image.ReferenceImageResolver;
import com.solesonic.service.litellm.LiteLlmSessionId;
import com.solesonic.service.llm.UserLlmKeyService;
import com.solesonic.service.user.UserProfileService;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.solesonic.model.image.MediaOrientation.LANDSCAPE;
import static com.solesonic.model.video.VideoGenerationErrorCode.INVALID_DURATION;
import static com.solesonic.model.video.VideoGenerationErrorCode.INVALID_PROMPT;
import static com.solesonic.model.video.VideoGenerationErrorCode.INVALID_REFERENCE_IMAGE;
import static com.solesonic.model.video.VideoGenerationErrorCode.RATE_LIMITED;

/**
 * Starts videos on the user's own model key. Rendering takes minutes, so this only queues the job
 * with the video service and records it; {@link VideoJobPoller} follows it to the end.
 * <p>
 * Admission is counted in the database, not held in memory, so it survives a restart: one video
 * rendering per user, and a small number in total, because they all share one GPU.
 */
@Service
public class VideoGenerationService {
    private static final Logger log = LoggerFactory.getLogger(VideoGenerationService.class);

    private final LiteLlmVideoClient liteLlmVideoClient;
    private final GeneratedVideoService generatedVideoService;
    private final GeneratedImageRepository generatedImageRepository;
    private final ChatMessageRepository chatMessageRepository;
    private final ChatRepository chatRepository;
    private final ReferenceImageResolver referenceImageResolver;
    private final UserLlmKeyService userLlmKeyService;
    private final UserProfileService userProfileService;
    private final int defaultSeconds;
    private final int maxSeconds;
    private final int maxPendingPerUser;
    private final int maxPending;

    public VideoGenerationService(LiteLlmVideoClient liteLlmVideoClient,
                                  GeneratedVideoService generatedVideoService,
                                  GeneratedImageRepository generatedImageRepository,
                                  ChatMessageRepository chatMessageRepository,
                                  ChatRepository chatRepository,
                                  ReferenceImageResolver referenceImageResolver,
                                  UserLlmKeyService userLlmKeyService,
                                  UserProfileService userProfileService,
                                  @Value("${solesonic.llm.video.default-seconds}") int defaultSeconds,
                                  @Value("${solesonic.llm.video.max-seconds}") int maxSeconds,
                                  @Value("${solesonic.llm.video.max-pending-per-user}") int maxPendingPerUser,
                                  @Value("${solesonic.llm.video.max-pending}") int maxPending) {
        this.liteLlmVideoClient = liteLlmVideoClient;
        this.generatedVideoService = generatedVideoService;
        this.generatedImageRepository = generatedImageRepository;
        this.chatMessageRepository = chatMessageRepository;
        this.chatRepository = chatRepository;
        this.referenceImageResolver = referenceImageResolver;
        this.userLlmKeyService = userLlmKeyService;
        this.userProfileService = userProfileService;
        this.defaultSeconds = defaultSeconds;
        this.maxSeconds = maxSeconds;
        this.maxPendingPerUser = maxPendingPerUser;
        this.maxPending = maxPending;
    }

    public int defaultSeconds() {
        return defaultSeconds;
    }

    public int maxSeconds() {
        return maxSeconds;
    }

    /**
     * A video the chat model or {@code /generate_video} asked for, shown in the chat. The first usable
     * image attached to the message is the first frame; an attachment that cannot be used is skipped.
     */
    public GeneratedVideoSummary startInChat(String prompt, Integer seconds, MediaOrientation orientation, List<UUID> referenceAttachmentIds,
                                             UUID userId, UUID chatId) {
        Optional<ChatAttachment> attachment = referenceImageResolver.usableAttachments(userId, referenceAttachmentIds)
                .stream()
                .findFirst();

        LiteLlmVideoClient.FirstFrame firstFrame = attachment
                .map(chatAttachment -> new LiteLlmVideoClient.FirstFrame(chatAttachment.getFileData(), chatAttachment.getContentType()))
                .orElse(null);

        return start(prompt, seconds, orientation, firstFrame, attachment.map(ChatAttachment::getId).orElse(null), null,
                userId, chatId, null);
    }

    /**
     * A video asked for outside a chat turn, such as "Animate" on a generated image. An image that is
     * named must be one the user may read, or the request is refused.
     */
    public GeneratedVideoSummary start(String prompt, Integer seconds, UUID referenceImageId, UUID userId,
                                       UUID chatId, UUID chatMessageId) {
        LiteLlmVideoClient.FirstFrame firstFrame = null;
        UUID resolvedChatId = chatId;

        if (chatMessageId != null) {
            // The message names the chat; it must be one of the caller's own, or the video is shown nowhere.
            UUID messageChatId = chatMessageRepository.findById(chatMessageId)
                    .map(ChatMessage::getChatId)
                    .filter(messageChat -> chatRepository.findByIdAndUserId(messageChat, userId).isPresent())
                    .orElseThrow(() -> new VideoGenerationException(INVALID_REFERENCE_IMAGE));

            if (chatId != null && !chatId.equals(messageChatId)) {
                throw new VideoGenerationException(INVALID_REFERENCE_IMAGE);
            }

            resolvedChatId = messageChatId;
        }

        if (referenceImageId != null) {
            GeneratedImage generatedImage = generatedImageRepository.findReadableByIdAndUserId(referenceImageId, userId)
                    .orElseThrow(() -> new VideoGenerationException(INVALID_REFERENCE_IMAGE));

            firstFrame = new LiteLlmVideoClient.FirstFrame(generatedImage.getImageData(), generatedImage.getContentType());
        }

        return start(prompt, seconds, LANDSCAPE, firstFrame, null, referenceImageId, userId, resolvedChatId, chatMessageId);
    }

    private GeneratedVideoSummary start(String prompt, Integer seconds, MediaOrientation orientation, LiteLlmVideoClient.FirstFrame firstFrame,
                                        UUID referenceAttachmentId, UUID referenceImageId,
                                        UUID userId, UUID chatId, UUID chatMessageId) {
        String trimmedPrompt = StringUtils.trimToNull(prompt);

        if (trimmedPrompt == null) {
            throw new VideoGenerationException(INVALID_PROMPT);
        }

        int length = seconds == null ? defaultSeconds : seconds;

        if (length < 1 || length > maxSeconds) {
            throw new VideoGenerationException(INVALID_DURATION);
        }

        admit(userId);

        LlmApiKey llmApiKey = userLlmKeyService.requireKey(userId);

        // The video service renders an animated image in that image's shape, so the row says the same.
        String size = (firstFrame == null ? orientation : orientation(firstFrame, orientation)).videoSize();

        // The turn's own session in LiteLLM, kept on the row so the poller's calls for this video join it.
        String sessionId = LiteLlmSessionId.current();

        LiteLlmVideoClient.ProviderVideo providerVideo = liteLlmVideoClient.create(trimmedPrompt, length, size,
                firstFrame, llmApiKey, archiveUser(userId), sessionId);

        GeneratedVideo generatedVideo = generatedVideoService.create(userId, chatId, chatMessageId, trimmedPrompt,
                liteLlmVideoClient.model(), providerVideo, length, size, referenceAttachmentId, referenceImageId, sessionId);

        log.info("Started video {} for user {}: {} s{}", generatedVideo.getId(), userId, length,
                firstFrame == null ? "" : " from an image");

        return generatedVideoService.summary(generatedVideo);
    }

    /**
     * The first frame's shape, or {@code fallback} when it cannot be read: Java reads PNG and JPEG, not WebP.
     */
    private static MediaOrientation orientation(LiteLlmVideoClient.FirstFrame firstFrame, MediaOrientation fallback) {
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(firstFrame.bytes()));

            return image == null ? fallback : MediaOrientation.of(image.getWidth(), image.getHeight());
        } catch (IOException ioException) {
            log.debug("Could not read the first frame's size", ioException);

            return fallback;
        }
    }

    private void admit(UUID userId) {
        if (generatedVideoService.countPendingForUser(userId) >= maxPendingPerUser) {
            log.info("Refusing a video for user {}: {} already rendering", userId, maxPendingPerUser);
            throw new VideoGenerationException(RATE_LIMITED);
        }

        if (generatedVideoService.countPending() >= maxPending) {
            log.warn("Refusing a video for user {}: {} videos already rendering", userId, maxPending);
            throw new VideoGenerationException(RATE_LIMITED);
        }
    }

    /**
     * Who the video service files its archive copy under: the username, or the user id.
     */
    private String archiveUser(UUID userId) {
        return userProfileService.username(userId)
                .filter(username -> !username.isBlank())
                .orElse(userId.toString());
    }

    /**
     * Roughly how long a clip of this length takes, in whole minutes, for telling the user what to
     * expect: about 80 s of rendering per second of video (LTX-2.5 DFR in 10 s segments), plus queueing.
     */
    public static int estimatedMinutes(int seconds) {
        return Math.max(2, (int) Math.ceil(seconds * 80 / 60.0) + 1);
    }
}
