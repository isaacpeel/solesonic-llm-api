package com.solesonic.service.video;

import com.openai.client.OpenAIClient;
import com.openai.core.JsonValue;
import com.openai.core.MultipartField;
import com.openai.core.http.HttpResponse;
import com.openai.errors.OpenAIException;
import com.openai.errors.OpenAIServiceException;
import com.openai.models.videos.Video;
import com.openai.models.videos.VideoCreateParams;
import com.openai.models.videos.VideoDownloadContentParams;
import com.openai.models.videos.VideoRetrieveParams;
import com.openai.models.videos.VideoSeconds;
import com.openai.models.videos.VideoSize;
import com.solesonic.exception.video.VideoGenerationException;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.service.litellm.LiteLlmSessionId;
import com.solesonic.model.video.VideoGenerationErrorCode;
import com.solesonic.model.video.VideoStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import static com.solesonic.config.openai.VideoOpenAiConfig.VIDEO_OPENAI_CLIENT;
import static com.solesonic.model.video.VideoGenerationErrorCode.BACKEND_UNAVAILABLE;
import static com.solesonic.model.video.VideoGenerationErrorCode.FORBIDDEN;
import static com.solesonic.model.video.VideoGenerationErrorCode.GENERATION_TIMEOUT;
import static com.solesonic.model.video.VideoGenerationErrorCode.INTERNAL;
import static com.solesonic.model.video.VideoGenerationErrorCode.INVALID_DURATION;
import static com.solesonic.model.video.VideoGenerationErrorCode.INVALID_PROMPT;
import static com.solesonic.model.video.VideoGenerationErrorCode.INVALID_REFERENCE_IMAGE;
import static com.solesonic.model.video.VideoGenerationErrorCode.RATE_LIMITED;

/**
 * Talks to LiteLLM's OpenAI video routes ({@code /v1/videos}). The only class that knows the SDK's
 * video types.
 * <p>
 * Every call carries the user's own key as a per-request header. A create also names the user in
 * the {@code user} field, which the video service files its archive copy under. Failures leave as
 * one {@link VideoGenerationErrorCode}; the upstream detail is logged and never returned.
 */
@Component
public class LiteLlmVideoClient {
    private static final Logger log = LoggerFactory.getLogger(LiteLlmVideoClient.class);

    private static final int MAX_CAUSE_DEPTH = 10;

    private final OpenAIClient openAiClient;
    private final String model;

    public LiteLlmVideoClient(@Qualifier(VIDEO_OPENAI_CLIENT) OpenAIClient openAiClient,
                              @Value("${solesonic.llm.video.model}") String model) {
        this.openAiClient = openAiClient;
        this.model = model;
    }

    public String model() {
        return model;
    }

    /**
     * Queues a video and returns the job as accepted.
     *
     * @param firstFrame the image to animate, or null for text to video
     * @param user       the username, or the user id when there is none
     * @param sessionId  the LiteLLM session to file the video under
     */
    public ProviderVideo create(String prompt, int seconds, String size, FirstFrame firstFrame, LlmApiKey llmApiKey, String user,
                                String sessionId) {
        VideoCreateParams.Builder builder = VideoCreateParams.builder()
                .model(model)
                .prompt(prompt)
                .seconds(VideoSeconds.of(Integer.toString(seconds)))
                .size(VideoSize.of(size))
                .putAdditionalBodyProperty("user", JsonValue.from(user))
                .putAdditionalBodyProperty(LiteLlmSessionId.VIDEO_REQUEST_FIELD, JsonValue.from(sessionId))
                .putAdditionalHeader(HttpHeaders.AUTHORIZATION, llmApiKey.bearer())
                .putAdditionalHeader(LiteLlmSessionId.HEADER, sessionId);

        if (firstFrame != null) {
            builder.inputReference(MultipartField.<VideoCreateParams.InputReference>builder()
                    .value(VideoCreateParams.InputReference.ofStream(new ByteArrayInputStream(firstFrame.bytes())))
                    .contentType(firstFrame.contentType())
                    .filename("first-frame." + extension(firstFrame.contentType()))
                    .build());
        }

        VideoCreateParams videoCreateParams = builder.build();

        return call(() -> providerVideo(openAiClient.videos().create(videoCreateParams)), true);
    }

    /**
     * @param sessionId the session the video was created under, or null to let LiteLLM choose one
     */
    public ProviderVideo retrieve(String providerVideoId, LlmApiKey llmApiKey, String sessionId) {
        VideoRetrieveParams.Builder builder = VideoRetrieveParams.builder()
                .videoId(providerVideoId)
                .putAdditionalHeader(HttpHeaders.AUTHORIZATION, llmApiKey.bearer());

        if (sessionId != null) {
            builder.putAdditionalHeader(LiteLlmSessionId.HEADER, sessionId);
        }

        VideoRetrieveParams videoRetrieveParams = builder.build();

        return call(() -> providerVideo(openAiClient.videos().retrieve(videoRetrieveParams)), false);
    }

    /**
     * Streams a completed video's MP4 into {@code target}, through a temporary file beside it.
     *
     * @param sessionId the session the video was created under, or null to let LiteLLM choose one
     */
    public void downloadTo(String providerVideoId, LlmApiKey llmApiKey, Path target, String sessionId) {
        VideoDownloadContentParams.Builder builder = VideoDownloadContentParams.builder()
                .videoId(providerVideoId)
                .putAdditionalHeader(HttpHeaders.AUTHORIZATION, llmApiKey.bearer());

        if (sessionId != null) {
            builder.putAdditionalHeader(LiteLlmSessionId.HEADER, sessionId);
        }

        VideoDownloadContentParams videoDownloadContentParams = builder.build();

        Path temporary = target.resolveSibling("." + target.getFileName() + ".download");

        call(() -> {
            try (HttpResponse httpResponse = openAiClient.videos().downloadContent(videoDownloadContentParams);
                 InputStream body = httpResponse.body()) {
                Files.copy(body, temporary, StandardCopyOption.REPLACE_EXISTING);

                if (Files.size(temporary) == 0) {
                    log.error("The video service returned an empty clip for {}", providerVideoId);
                    throw new VideoGenerationException(BACKEND_UNAVAILABLE);
                }

                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);

                return null;
            } catch (IOException ioException) {
                throw new UncheckedIOException("Could not write the video download to " + target, ioException);
            } finally {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ioException) {
                    log.warn("Could not delete {}: {}", temporary, ioException.getMessage());
                }
            }
        }, false);
    }

    private static ProviderVideo providerVideo(Video video) {
        return new ProviderVideo(
                video.id(),
                VideoStatus.of(video.status().asString()),
                (int) Math.max(0, Math.min(100, video.progress())),
                video.error().map(error -> error.code()).orElse(null));
    }

    private static <T> T call(Supplier<T> request, boolean create) {
        try {
            return request.get();
        } catch (OpenAIException openAiException) {
            throw classify(openAiException, create);
        }
    }

    private static VideoGenerationException classify(OpenAIException openAiException, boolean create) {
        if (openAiException instanceof OpenAIServiceException openAiServiceException) {
            return fromService(openAiServiceException, create);
        }

        log.error("Video generation could not reach the video service", openAiException);

        Throwable cause = openAiException;

        for (int depth = 0; cause != null && depth < MAX_CAUSE_DEPTH; depth++) {
            if (cause instanceof InterruptedIOException || cause instanceof TimeoutException) {
                return new VideoGenerationException(BACKEND_UNAVAILABLE, openAiException);
            }

            if (cause instanceof ConnectException || cause instanceof UnknownHostException) {
                return new VideoGenerationException(BACKEND_UNAVAILABLE, openAiException);
            }

            if (cause == cause.getCause()) {
                break;
            }

            cause = cause.getCause();
        }

        return new VideoGenerationException(INTERNAL, openAiException);
    }

    /**
     * LiteLLM re-wraps the video service's errors, so its parameter name may arrive only inside
     * LiteLLM's message; it is looked for there as well.
     */
    private static VideoGenerationException fromService(OpenAIServiceException openAiServiceException, boolean create) {
        int status = openAiServiceException.statusCode();
        String detail = (openAiServiceException.getMessage() + " " + openAiServiceException.body()).toLowerCase(Locale.ROOT);

        log.warn("The video service refused a {}: status {}", create ? "create" : "lookup", status);
        log.debug("Video service error body: {}", openAiServiceException.body());

        if (status == 401 || status == 403) {
            return new VideoGenerationException(FORBIDDEN, openAiServiceException);
        }

        if (status == 429) {
            return new VideoGenerationException(RATE_LIMITED, openAiServiceException);
        }

        if (status == 400 || status == 413) {
            if (detail.contains("seconds")) {
                return new VideoGenerationException(INVALID_DURATION, openAiServiceException);
            }

            if (detail.contains("input_reference") || status == 413) {
                return new VideoGenerationException(INVALID_REFERENCE_IMAGE, openAiServiceException);
            }

            if (detail.contains("prompt")) {
                return new VideoGenerationException(INVALID_PROMPT, openAiServiceException);
            }
        }

        if (status == 408 || status == 504) {
            return new VideoGenerationException(GENERATION_TIMEOUT, openAiServiceException);
        }

        if (status == 404 || status == 502 || status == 503 || detail.contains("no_workflow")) {
            return new VideoGenerationException(BACKEND_UNAVAILABLE, openAiServiceException);
        }

        return new VideoGenerationException(INTERNAL, openAiServiceException);
    }

    private static String extension(String contentType) {
        return switch (contentType) {
            case "image/jpeg" -> "jpg";
            case "image/webp" -> "webp";
            default -> "png";
        };
    }

    /**
     * A job as the video service reports it.
     *
     * @param errorCode the service's code when failed, such as {@code generation_timeout}; null otherwise
     */
    public record ProviderVideo(String id, VideoStatus status, int progress, String errorCode) {
    }

    /**
     * The image a video starts from.
     */
    public record FirstFrame(byte[] bytes, String contentType) {
    }
}
