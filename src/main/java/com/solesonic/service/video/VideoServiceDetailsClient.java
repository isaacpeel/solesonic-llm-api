package com.solesonic.service.video;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads what LiteLLM does not pass on from solesonic-video-generation: the prompt as the service
 * rewrote it, and a thumbnail of the clip. LiteLLM's video object has a fixed set of fields and drops
 * {@code revised_prompt}, and its content route ignores {@code variant} and always returns the MP4, so
 * both are read from the service directly, on this host, by the service's own video id, which LiteLLM wraps
 * in its id ({@code video_} + base64 of {@code litellm:...;video_id:<id>;...}).
 * <p>
 * Best effort and display only: any failure is an empty answer, never an error.
 */
@Component
public class VideoServiceDetailsClient {
    private static final Logger log = LoggerFactory.getLogger(VideoServiceDetailsClient.class);

    private static final String PREFIX = "video_";
    private static final Pattern SERVICE_ID = Pattern.compile("video_id:(video_[0-9a-f]{32})");
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final RestClient restClient;

    public VideoServiceDetailsClient(RestClient.Builder restClientBuilder,
                                     @Value("${solesonic.llm.video.service-uri}") String serviceUri) {
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(TIMEOUT).build());
        requestFactory.setReadTimeout(TIMEOUT);

        this.restClient = restClientBuilder.clone().baseUrl(serviceUri).requestFactory(requestFactory).build();
    }

    /**
     * The render's live progress, read from the service directly because LiteLLM's video object drops
     * {@code progress_message}. Polled often, so a failure is logged at debug.
     */
    public Optional<LiveProgress> progress(String providerVideoId) {
        Optional<String> serviceId = serviceId(providerVideoId);

        if (serviceId.isEmpty()) {
            return Optional.empty();
        }

        try {
            ServiceVideo serviceVideo = restClient.get().uri("/v1/videos/{id}", serviceId.get()).retrieve().body(ServiceVideo.class);

            if (serviceVideo == null || serviceVideo.progress() == null) {
                return Optional.empty();
            }

            return Optional.of(new LiveProgress(serviceVideo.progress(), serviceVideo.progressMessage()));
        } catch (RestClientException restClientException) {
            log.debug("Could not read the progress of {}: {}", serviceId.get(), restClientException.getMessage());
            return Optional.empty();
        }
    }

    public Optional<String> revisedPrompt(String providerVideoId) {
        Optional<String> serviceId = serviceId(providerVideoId);

        if (serviceId.isEmpty()) {
            return Optional.empty();
        }

        try {
            ServiceVideo serviceVideo = restClient.get().uri("/v1/videos/{id}", serviceId.get()).retrieve().body(ServiceVideo.class);

            return Optional.ofNullable(serviceVideo).map(ServiceVideo::revisedPrompt).filter(prompt -> !prompt.isBlank());
        } catch (RestClientException restClientException) {
            log.info("Could not read the rewritten prompt of {}: {}", serviceId.get(), restClientException.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Writes the clip's thumbnail (the service's {@code thumbnail} content variant) to {@code target},
     * through a temporary file beside it.
     *
     * @return the thumbnail's MIME type; empty when there is none to be had, or the answer is not an image
     */
    public Optional<String> downloadThumbnailTo(String providerVideoId, Path target) {
        Optional<String> serviceId = serviceId(providerVideoId);

        if (serviceId.isEmpty()) {
            return Optional.empty();
        }

        try {
            ResponseEntity<byte[]> response = restClient.get()
                    .uri("/v1/videos/{id}/content?variant=thumbnail", serviceId.get())
                    .retrieve()
                    .toEntity(byte[].class);

            MediaType mediaType = response.getHeaders().getContentType();
            byte[] body = response.getBody();

            if (mediaType == null || !"image".equals(mediaType.getType()) || body == null || body.length == 0) {
                log.warn("The video service answered the thumbnail of {} with {} ({} bytes), not an image",
                        serviceId.get(), mediaType, body == null ? 0 : body.length);
                return Optional.empty();
            }

            Path temporary = target.resolveSibling("." + target.getFileName() + ".download");

            try {
                Files.write(temporary, body);
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temporary);
            }

            return Optional.of(mediaType.getType() + "/" + mediaType.getSubtype());
        } catch (RestClientException | IOException exception) {
            log.info("Could not fetch the thumbnail of {}: {}", serviceId.get(), exception.getMessage());
            return Optional.empty();
        }
    }

    /**
     * The video service's own id inside LiteLLM's, or empty when the id is not in that shape.
     */
    static Optional<String> serviceId(String providerVideoId) {
        if (providerVideoId == null || !providerVideoId.startsWith(PREFIX)) {
            return Optional.empty();
        }

        try {
            String decoded = new String(Base64.getDecoder().decode(providerVideoId.substring(PREFIX.length())), StandardCharsets.UTF_8);
            Matcher matcher = SERVICE_ID.matcher(decoded);

            return matcher.find() ? Optional.of(matcher.group(1)) : Optional.empty();
        } catch (IllegalArgumentException illegalArgumentException) {
            return Optional.empty();
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ServiceVideo(@JsonProperty("revised_prompt") String revisedPrompt,
                        Integer progress,
                        @JsonProperty("progress_message") String progressMessage) {
    }

    /**
     * @param progress 0 to 100
     * @param message  what the render is doing now; null when the service does not say
     */
    public record LiveProgress(int progress, String message) {
    }
}
