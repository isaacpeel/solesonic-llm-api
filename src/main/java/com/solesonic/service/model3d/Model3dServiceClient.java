package com.solesonic.service.model3d;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.solesonic.exception.model3d.Model3dGenerationException;
import com.solesonic.model.model3d.Model3dErrorCode;
import com.solesonic.model.model3d.Model3dFormat;
import com.solesonic.model.model3d.Model3dKind;
import com.solesonic.model.model3d.Model3dStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Talks to solesonic-3d-generation on this host ({@code /v1/3d-models}), with the bearer token the two share. Called directly
 * because LiteLLM has no route for 3D models.
 */
@Component
public class Model3dServiceClient {
    private static final Logger log = LoggerFactory.getLogger(Model3dServiceClient.class);

    private static final String MODELS = "/v1/3d-models";
    private static final String MODEL = MODELS + "/{id}";

    private final RestClient restClient;

    public Model3dServiceClient(RestClient.Builder restClientBuilder,
                                @Value("${solesonic.llm.model3d.service-uri}") String serviceUri,
                                @Value("${solesonic.llm.model3d.service-token}") String serviceToken,
                                @Value("${solesonic.llm.model3d.read-timeout}") Duration readTimeout) {
        //HTTP/1.1: uvicorn answers the JDK client's HTTP/2 upgrade offer by dropping the request's body.
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build());
        requestFactory.setReadTimeout(readTimeout);

        this.restClient = restClientBuilder.clone()
                .baseUrl(serviceUri)
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + serviceToken)
                .build();
    }

    /**
     * Queues a model and returns the job as accepted.
     *
     * @param sizeMm the longest side of a sculpt, or null for the service's default
     * @param image  the picture to work from, or null
     */
    public ProviderModel create(Model3dKind kind, String prompt, Integer sizeMm, byte[] image, String user) {
        MultipartBodyBuilder body = new MultipartBodyBuilder();
        body.part("kind", kind.value());
        body.part("prompt", prompt);
        body.part("user", user);

        if (sizeMm != null) {
            body.part("size_mm", sizeMm.toString());
        }

        if (image != null) {
            body.part("image", new ByteArrayResource(image), MediaType.APPLICATION_OCTET_STREAM).filename("reference");
        }

        return call(() -> restClient.post()
                .uri(MODELS)
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(body.build())
                .retrieve()
                .body(ProviderModel.class));
    }

    public ProviderModel retrieve(UUID providerModelId) {
        return call(() -> restClient.get().uri(MODEL, providerModelId).retrieve().body(ProviderModel.class));
    }

    /**
     * Streams one of a completed model's files into {@code target}, through a temporary file beside it.
     */
    public void downloadTo(UUID providerModelId, Model3dFormat format, Path target) {
        Path temporary = target.resolveSibling("." + target.getFileName() + ".download");

        call(() -> restClient.get()
                .uri(MODEL + "/content?format={format}", providerModelId, format.value())
                .exchange((_, response) -> {
                    if (!response.getStatusCode().is2xxSuccessful()) {
                        throw response.createException();
                    }

                    try (InputStream inputStream = response.getBody()) {
                        Files.copy(inputStream, temporary, StandardCopyOption.REPLACE_EXISTING);
                        Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    } catch (IOException ioException) {
                        throw new UncheckedIOException("Could not write the download to " + target, ioException);
                    } finally {
                        Files.deleteIfExists(temporary);
                    }

                    return target;
                }));
    }

    /**
     * Removes a job whose files have been downloaded, so they are not kept twice.
     */
    public void delete(UUID providerModelId) {
        call(() -> restClient.delete().uri(MODEL, providerModelId).retrieve().toBodilessEntity());
    }

    private static <T> T call(Supplier<T> request) {
        try {
            T answer = request.get();

            if (answer == null) {
                log.error("The 3D service answered with nothing");
                throw new Model3dGenerationException(Model3dErrorCode.BACKEND_UNAVAILABLE);
            }

            return answer;
        } catch (RestClientResponseException restClientResponseException) {
            int status = restClientResponseException.getStatusCode().value();
            ProviderError providerError = providerError(restClientResponseException);

            log.warn("The 3D service answered {}: {}", status, providerError);

            throw new Model3dGenerationException(switch (status) {
                case 400, 413 -> providerError != null && "invalid_image".equals(providerError.code())
                        ? Model3dErrorCode.INVALID_REFERENCE_IMAGE
                        : Model3dErrorCode.GENERATION_FAILED;
                case 404, 422 -> Model3dErrorCode.GENERATION_FAILED;
                case 429 -> Model3dErrorCode.RATE_LIMITED;
                default -> Model3dErrorCode.BACKEND_UNAVAILABLE;
            }, restClientResponseException);
        } catch (RestClientException restClientException) {
            log.error("Could not reach the 3D service: {}", restClientException.getMessage());

            throw new Model3dGenerationException(Model3dErrorCode.BACKEND_UNAVAILABLE, restClientException);
        }
    }

    private static ProviderError providerError(RestClientResponseException restClientResponseException) {
        try {
            ProviderFailure providerFailure = restClientResponseException.getResponseBodyAs(ProviderFailure.class);

            return providerFailure == null ? null : providerFailure.error();
        } catch (RuntimeException runtimeException) {
            return null;
        }
    }

    /**
     * @param dimensionsMm width, depth and height; null until completed
     * @param error        why it failed; null unless failed
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ProviderModel(UUID id,
                                String status,
                                int progress,
                                @JsonProperty("progress_message") String progressMessage,
                                @JsonProperty("dimensions_mm") List<Double> dimensionsMm,
                                ProviderError error) {

        public Model3dStatus modelStatus() {
            return Model3dStatus.of(status);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ProviderError(String code, String message) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ProviderFailure(ProviderError error) {
    }
}
