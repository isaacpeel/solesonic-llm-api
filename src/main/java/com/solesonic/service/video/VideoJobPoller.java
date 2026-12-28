package com.solesonic.service.video;

import com.solesonic.exception.video.VideoGenerationException;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.push.PushEvent;
import com.solesonic.model.video.GeneratedVideo;
import com.solesonic.model.video.VideoGenerationErrorCode;
import com.solesonic.service.chat.events.NotificationService;
import com.solesonic.service.llm.UserLlmKeyService;
import com.solesonic.service.push.PushNotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Follows every video still rendering until it ends. Each pass asks the video service (through
 * LiteLLM, on the owner's key) for the job's status; a finished clip is downloaded once to local disk.
 * <p>
 * Driven by the database, not by memory, so a restart loses nothing: the next pass picks up every
 * pending row. A lookup that fails is tried again on the next pass, until the job's deadline, which
 * grows with its length. When a video in a chat ends, the chat is told on its side channel and the
 * owner gets a push if they are not looking.
 */
@Component
public class VideoJobPoller {
    private static final Logger log = LoggerFactory.getLogger(VideoJobPoller.class);

    private final GeneratedVideoService generatedVideoService;
    private final LiteLlmVideoClient liteLlmVideoClient;
    private final UserLlmKeyService userLlmKeyService;
    private final NotificationService notificationService;
    private final PushNotificationService pushNotificationService;
    private final VideoServiceDetailsClient videoServiceDetailsClient;
    private final Duration timeoutBase;
    private final Duration timeoutPerSecond;

    public VideoJobPoller(GeneratedVideoService generatedVideoService,
                          LiteLlmVideoClient liteLlmVideoClient,
                          UserLlmKeyService userLlmKeyService,
                          NotificationService notificationService,
                          PushNotificationService pushNotificationService,
                          VideoServiceDetailsClient videoServiceDetailsClient,
                          @Value("${solesonic.llm.video.timeout-base}") Duration timeoutBase,
                          @Value("${solesonic.llm.video.timeout-per-second}") Duration timeoutPerSecond) {
        this.generatedVideoService = generatedVideoService;
        this.liteLlmVideoClient = liteLlmVideoClient;
        this.userLlmKeyService = userLlmKeyService;
        this.notificationService = notificationService;
        this.pushNotificationService = pushNotificationService;
        this.videoServiceDetailsClient = videoServiceDetailsClient;
        this.timeoutBase = timeoutBase;
        this.timeoutPerSecond = timeoutPerSecond;
    }

    @Scheduled(fixedDelayString = "${solesonic.llm.video.poll-interval}")
    public void poll() {
        for (GeneratedVideo generatedVideo : generatedVideoService.pending()) {
            try {
                follow(generatedVideo);
            } catch (RuntimeException runtimeException) {
                log.error("Could not follow video {}; trying again on the next pass", generatedVideo.getId(), runtimeException);
            }
        }
    }

    void follow(GeneratedVideo generatedVideo) {
        if (ZonedDateTime.now().isAfter(deadline(generatedVideo))) {
            log.warn("Video {} has not finished by its deadline; marking it timed out", generatedVideo.getId());
            ended(generatedVideoService.fail(generatedVideo.getId(), VideoGenerationErrorCode.GENERATION_TIMEOUT));
            return;
        }

        Optional<LlmApiKey> llmApiKey = userLlmKeyService.findKey(generatedVideo.getUserId());

        if (llmApiKey.isEmpty()) {
            log.warn("The owner of video {} no longer has a model key; marking it failed", generatedVideo.getId());
            ended(generatedVideoService.fail(generatedVideo.getId(), VideoGenerationErrorCode.FORBIDDEN));
            return;
        }

        LiteLlmVideoClient.ProviderVideo providerVideo;

        try {
            providerVideo = liteLlmVideoClient.retrieve(generatedVideo.getProviderVideoId(), llmApiKey.get(), generatedVideo.getLiteLlmSessionId());
        } catch (VideoGenerationException videoGenerationException) {
            if (videoGenerationException.getErrorCode() == VideoGenerationErrorCode.FORBIDDEN) {
                ended(generatedVideoService.fail(generatedVideo.getId(), VideoGenerationErrorCode.FORBIDDEN));
                return;
            }

            log.warn("Status of video {} is unavailable ({}); trying again on the next pass",
                    generatedVideo.getId(), videoGenerationException.getErrorCode());
            return;
        }

        switch (providerVideo.status()) {
            case COMPLETED -> completed(generatedVideo, llmApiKey.get());
            case FAILED -> {
                log.warn("Video {} failed in the video service: {}", generatedVideo.getId(), providerVideo.errorCode());
                ended(generatedVideoService.fail(generatedVideo.getId(), errorCode(providerVideo.errorCode())));
            }
            default -> {
                if (providerVideo.status() != generatedVideo.getStatus() || providerVideo.progress() != generatedVideo.getProgress()) {
                    generatedVideoService.recordProgress(generatedVideo.getId(), providerVideo.status(), providerVideo.progress());
                }
            }
        }
    }

    private void completed(GeneratedVideo generatedVideo, LlmApiKey llmApiKey) {
        Path clip = generatedVideoService.clipPath(generatedVideo.getId());

        try {
            Files.createDirectories(clip.getParent());
        } catch (IOException ioException) {
            throw new UncheckedIOException("Could not create " + clip.getParent(), ioException);
        }

        liteLlmVideoClient.downloadTo(generatedVideo.getProviderVideoId(), llmApiKey, clip, generatedVideo.getLiteLlmSessionId());

        String revisedPrompt = videoServiceDetailsClient.revisedPrompt(generatedVideo.getProviderVideoId()).orElse(null);
        GeneratedVideo completed = generatedVideoService.complete(generatedVideo.getId(), size(clip), sha256(clip), revisedPrompt);

        log.info("Video {} completed: {} bytes", completed.getId(), completed.getFileSizeBytes());

        ended(completed);

        if (completed.getChatId() != null) {
            pushNotificationService.push(completed.getUserId(), new PushEvent.VideoReady(completed.getChatId(), completed.getId()));
        }
    }

    private void ended(GeneratedVideo generatedVideo) {
        if (generatedVideo.getChatId() != null) {
            notificationService.emitGeneratedVideo(generatedVideo.getChatId(), generatedVideoService.summary(generatedVideo));
        }
    }

    private ZonedDateTime deadline(GeneratedVideo generatedVideo) {
        return generatedVideo.getCreated().plus(timeoutBase).plus(timeoutPerSecond.multipliedBy(generatedVideo.getSeconds()));
    }

    /**
     * The video service's failure codes, mapped onto the ones the client renders copy for.
     */
    static VideoGenerationErrorCode errorCode(String providerErrorCode) {
        if (providerErrorCode == null) {
            return VideoGenerationErrorCode.GENERATION_FAILED;
        }

        return switch (providerErrorCode) {
            case "generation_timeout" -> VideoGenerationErrorCode.GENERATION_TIMEOUT;
            case "comfyui_unavailable", "no_workflow" -> VideoGenerationErrorCode.BACKEND_UNAVAILABLE;
            default -> VideoGenerationErrorCode.GENERATION_FAILED;
        };
    }

    private static long size(Path clip) {
        try {
            return Files.size(clip);
        } catch (IOException ioException) {
            throw new UncheckedIOException("Could not read the size of " + clip, ioException);
        }
    }

    private static String sha256(Path clip) {
        try {
            MessageDigest messageDigest = MessageDigest.getInstance("SHA-256");

            try (InputStream inputStream = new DigestInputStream(Files.newInputStream(clip), messageDigest)) {
                inputStream.transferTo(java.io.OutputStream.nullOutputStream());
            }

            return HexFormat.of().formatHex(messageDigest.digest());
        } catch (NoSuchAlgorithmException noSuchAlgorithmException) {
            throw new IllegalStateException("SHA-256 is not available", noSuchAlgorithmException);
        } catch (IOException ioException) {
            throw new UncheckedIOException("Could not read " + clip, ioException);
        }
    }
}
