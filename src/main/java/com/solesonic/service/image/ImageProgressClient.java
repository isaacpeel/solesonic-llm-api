package com.solesonic.service.image;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.solesonic.model.image.ImageGenerationProgress;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Reads the progress of a generation from the image service itself. The generation goes through
 * LiteLLM, which cannot carry progress back, so this asks the image service directly, naming the
 * request the only way both ends can: the {@code user} sent with it and the SHA-256 of the prompt.
 * <p>
 * Best-effort: any failure reads as "no progress yet" and never touches the generation.
 */
@Component
public class ImageProgressClient {
    private static final Logger log = LoggerFactory.getLogger(ImageProgressClient.class);

    private static final Duration TIMEOUT = Duration.ofSeconds(2);
    private static final String PROGRESS_PATH = "/v1/images/progress";

    private final RestClient restClient;

    public ImageProgressClient(RestClient.Builder restClientBuilder,
                               @Value("${solesonic.llm.image.progress-uri:}") String progressUri) {
        if (StringUtils.isBlank(progressUri)) {
            this.restClient = null;
            log.info("Image progress is off: solesonic.llm.image.progress-uri is not set");
            return;
        }

        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(TIMEOUT).build());
        requestFactory.setReadTimeout(TIMEOUT);

        this.restClient = restClientBuilder.clone()
                .baseUrl(progressUri)
                .requestFactory(requestFactory)
                .build();
    }

    public boolean isEnabled() {
        return restClient != null;
    }

    public Optional<ImageGenerationProgress> read(String user, String prompt) {
        if (restClient == null) {
            return Optional.empty();
        }

        try {
            ImageServiceProgress imageServiceProgress = restClient.get()
                    .uri(uriBuilder -> uriBuilder.path(PROGRESS_PATH)
                            .queryParam("user", user)
                            .queryParam("prompt_sha256", sha256(prompt))
                            .build())
                    .exchange((_, response) -> response.getStatusCode().isSameCodeAs(HttpStatus.OK)
                            ? response.bodyTo(ImageServiceProgress.class)
                            : null);

            if (imageServiceProgress == null || imageServiceProgress.stage() == null || imageServiceProgress.percent() == null) {
                return Optional.empty();
            }

            return Optional.of(new ImageGenerationProgress(imageServiceProgress.stage(),
                    Math.clamp(imageServiceProgress.percent(), 0, 99), imageServiceProgress.message()));
        } catch (RuntimeException runtimeException) {
            log.debug("Could not read image progress: {}", runtimeException.getMessage());

            return Optional.empty();
        }
    }

    static String sha256(String prompt) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(prompt.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException noSuchAlgorithmException) {
            throw new IllegalStateException("SHA-256 is not available", noSuchAlgorithmException);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ImageServiceProgress(String stage, Integer percent, String message) {
    }
}
