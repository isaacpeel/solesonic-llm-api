package com.solesonic.service.video;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads what LiteLLM does not pass on from solesonic-video-generation: the prompt as the service
 * rewrote it. LiteLLM's video object has a fixed set of fields and drops {@code revised_prompt}, so it
 * is read from the service directly, on this host, by the service's own video id, which LiteLLM wraps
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
    record ServiceVideo(@JsonProperty("revised_prompt") String revisedPrompt) {
    }
}
