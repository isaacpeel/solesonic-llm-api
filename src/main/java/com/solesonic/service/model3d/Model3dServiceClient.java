package com.solesonic.service.model3d;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.solesonic.exception.model3d.Model3dGenerationException;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.model3d.Model3dErrorCode;
import com.solesonic.model.model3d.Model3dFormat;
import com.solesonic.model.model3d.Model3dKind;
import com.solesonic.model.model3d.Model3dStatus;
import com.solesonic.service.litellm.LiteLlmSessionId;
import org.apache.commons.lang3.Strings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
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
 * Talks to solesonic-3d-generation. A model is started through LiteLLM on the user's own key, as an image is, because
 * LiteLLM records its price there; the answer has the job's id where an image's URL would be. Everything after that is free,
 * so it goes to the service on this host directly, with the bearer token the two share.
 */
@Component
public class Model3dServiceClient {
    private static final Logger log = LoggerFactory.getLogger(Model3dServiceClient.class);

    private static final String IMAGES = "/images/generations";
    private static final String MODEL_PREFIX = "solesonic-3d-";
    private static final String INVALID_IMAGE = "invalid_image";
    private static final String MODEL = "/v1/3d-models/{id}";

    private final RestClient restClient;
    private final RestClient liteLlmRestClient;

    public Model3dServiceClient(RestClient.Builder restClientBuilder,
                                @Value("${solesonic.llm.model3d.service-uri}") String serviceUri,
                                @Value("${solesonic.llm.model3d.service-token}") String serviceToken,
                                @Value("${spring.ai.openai.base-url}") String liteLlmUri,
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
        this.liteLlmRestClient = restClientBuilder.clone()
                .baseUrl(liteLlmUri)
                .requestFactory(requestFactory)
                .build();
    }

    /**
     * Queues a model, which charges the user's key, and returns the job as accepted.
     *
     * @param sizeMm the longest side of a sculpt, or null for the service's default
     * @param image  the picture to work from, or null
     */
    public ProviderModel create(Model3dKind kind, String prompt, Integer sizeMm, byte[] image, String user, LlmApiKey llmApiKey) {
        ModelRequest modelRequest = new ModelRequest(MODEL_PREFIX + kind.value(), prompt, sizeMm, user, image);

        ModelResponse modelResponse = call(() -> liteLlmRestClient.post()
                .uri(IMAGES)
                .header(HttpHeaders.AUTHORIZATION, llmApiKey.bearer())
                .header(LiteLlmSessionId.HEADER, LiteLlmSessionId.current())
                .contentType(MediaType.APPLICATION_JSON)
                .body(modelRequest)
                .retrieve()
                .body(ModelResponse.class));

        return new ProviderModel(modelResponse.data().getFirst().url(), "queued", 0, null, null, null);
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
                case 400, 413 -> providerError != null && Strings.CS.contains(providerError.message(), INVALID_IMAGE)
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

    /**
     * @param image sent as base64
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ModelRequest(String model, String prompt, @JsonProperty("size_mm") Integer sizeMm, String user, byte[] image) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ModelResponse(List<Job> data) {
        @JsonIgnoreProperties(ignoreUnknown = true)
        record Job(UUID url) {
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ProviderFailure(ProviderError error) {
    }
}
