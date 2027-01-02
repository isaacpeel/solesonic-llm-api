package com.solesonic.service.model3d;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.solesonic.exception.model3d.Model3dServiceException;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.service.litellm.LiteLlmSessionId;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Talks to solesonic-3d-generation, which owns everything about 3D models. It has no public address: this is how a chat and its user
 * reach it. A design is ordered directly and free of charge; each of its pieces is then started through LiteLLM on the user's own key,
 * as an image is, because LiteLLM records its price there. Every other call shows the token the two services share, except a user's
 * own request ({@link #passOn}), which shows the user's.
 */
@Component
public class Model3dServiceClient {
    private static final Logger log = LoggerFactory.getLogger(Model3dServiceClient.class);

    public static final int MAX_PICTURES = 4;

    private static final String IMAGES = "/images/generations";
    private static final String ORDERS = "/v1/orders";
    private static final String MODELS = "/v1/3d-models";
    private static final String EVENTS = "/v1/events";
    private static final String PICTURES = "/v1/pictures";

    private static final ParameterizedTypeReference<List<Map<String, Object>>> SUMMARIES = new ParameterizedTypeReference<>() {
    };

    private final RestClient restClient;
    private final RestClient userRestClient;
    private final RestClient liteLlmRestClient;
    private final String serviceUri;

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

        this.serviceUri = serviceUri;
        this.userRestClient = restClientBuilder.clone().requestFactory(requestFactory).build();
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
     * Has a design checked and kept, with nothing started or charged yet. A refusal says why, for the user.
     */
    public Order order(OrderRequest orderRequest) {
        return call(() -> restClient.post().uri(ORDERS)
                .contentType(MediaType.APPLICATION_JSON)
                .body(orderRequest)
                .retrieve()
                .body(Order.class));
    }

    /**
     * Keeps pictures for the expert to look at while it works out a part. The service deletes them after a day.
     *
     * @param images at most {@link #MAX_PICTURES}
     */
    public UUID keepPictures(List<byte[]> images) {
        return call(() -> restClient.post().uri(PICTURES)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new PicturesRequest("part", images))
                .retrieve()
                .body(Pictures.class)).id();
    }

    /**
     * Starts one piece of an order, which charges the user's key.
     */
    public void start(Piece piece, String user, LlmApiKey llmApiKey) {
        call(() -> liteLlmRestClient.post().uri(IMAGES)
                .header(HttpHeaders.AUTHORIZATION, llmApiKey.bearer())
                .header(LiteLlmSessionId.HEADER, LiteLlmSessionId.current())
                .contentType(MediaType.APPLICATION_JSON)
                .body(new StartRequest(piece.model(), "An ordered piece", piece.modelId(), user))
                .retrieve()
                .toBodilessEntity());
    }

    public OrderState orderState(UUID orderId) {
        return call(() -> restClient.get().uri(ORDERS + "/{id}", orderId).retrieve().body(OrderState.class));
    }

    /**
     * Models as the client reads them, oldest first. Ones that are gone are left out.
     */
    public List<Map<String, Object>> models(Collection<UUID> modelIds) {
        return call(() -> restClient.get()
                .uri(uriBuilder -> uriBuilder.path(MODELS).queryParam("id", modelIds.toArray()).build())
                .retrieve()
                .body(SUMMARIES));
    }

    /**
     * The user's finished models of a chat, newest first.
     */
    public List<ChatModel> chatModels(UUID chatId, UUID userId) {
        return call(() -> restClient.get()
                .uri("/v1/chats/{chatId}/models?user={userId}", chatId, userId)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {
                }));
    }

    /**
     * Deletes a model and its files. One that is gone already is no failure.
     */
    public void delete(UUID modelId) {
        call(() -> restClient.delete().uri(MODELS + "/{id}", modelId)
                .retrieve()
                .onStatus(status -> status.value() == 404, (_, _) -> {
                })
                .toBodilessEntity());
    }

    /**
     * What chats have to be told. Each stays until {@link #deleteEvent}.
     */
    public List<Event> events() {
        return call(() -> restClient.get().uri(EVENTS).retrieve().body(new ParameterizedTypeReference<>() {
        }));
    }

    public void deleteEvent(long eventId) {
        call(() -> restClient.delete().uri(EVENTS + "/{id}", eventId).retrieve().toBodilessEntity());
    }

    /**
     * A user's own request, with the user's own token: the service decides what they may see.
     *
     * @param pathAndQuery encoded, from {@code /3d-models} on
     */
    public <T> T passOn(HttpMethod method, String pathAndQuery, String authorization, byte @Nullable [] body,
                        RestClient.RequestHeadersSpec.ExchangeFunction<T> answer) {
        RestClient.RequestBodySpec request = userRestClient.method(method)
                .uri(URI.create(serviceUri + pathAndQuery))
                .header(HttpHeaders.AUTHORIZATION, authorization);

        if (body != null && body.length > 0) {
            request.contentType(MediaType.APPLICATION_JSON).body(body);
        }

        return request.exchange(answer);
    }

    private static <T> T call(Supplier<T> request) {
        try {
            T answer = request.get();

            if (answer == null) {
                throw new Model3dServiceException("The 3D service answered with nothing", null, null);
            }

            return answer;
        } catch (RestClientResponseException restClientResponseException) {
            Refusal refusal = refusal(restClientResponseException);
            log.warn("The 3D service answered {}: {}", restClientResponseException.getStatusCode().value(), refusal == null ? null : refusal.code());

            throw new Model3dServiceException("The 3D service answered " + restClientResponseException.getStatusCode().value(),
                    refusal == null ? null : refusal.text(), restClientResponseException);
        } catch (RestClientException restClientException) {
            log.error("Could not reach the 3D service: {}", restClientException.getMessage());
            throw new Model3dServiceException("The 3D service could not be reached", null, restClientException);
        }
    }

    private static @Nullable Refusal refusal(RestClientResponseException restClientResponseException) {
        try {
            Failure failure = restClientResponseException.getResponseBodyAs(Failure.class);
            return failure == null ? null : failure.error();
        } catch (RuntimeException runtimeException) {
            return null;
        }
    }

    /**
     * @param order       the design as the expert wrote it
     * @param attachments the files of the chat that it names
     */
    public record OrderRequest(UUID userId, String username, UUID chatId, Map<String, Object> order, List<Attachment> attachments) {
    }

    /**
     * @param data sent as base64
     */
    public record Attachment(UUID id, String contentType, byte[] data) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Order(UUID id, List<Piece> pieces) {
    }

    /**
     * @param model the LiteLLM model that has its price
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Piece(UUID modelId, String model) {
    }

    /**
     * @param started the pieces that are being made
     * @param reply   what to tell the user
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record OrderState(List<UUID> started, String reply) {
    }

    /**
     * A finished model that can be changed.
     *
     * @param dimensionsMm width, depth and height
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ChatModel(UUID modelId, String kind, String prompt, @Nullable List<Double> dimensionsMm) {
    }

    /**
     * @param event {@code ended} or {@code deleted}
     * @param model the model as the client reads it; null once it is gone
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Event(long id, String event, UUID modelId, UUID chatId, UUID userId, @Nullable Map<String, Object> model) {
    }

    /**
     * @param images sent as base64
     */
    record PicturesRequest(String kind, List<byte[]> images) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Pictures(UUID id) {
    }

    record StartRequest(String model, String prompt, UUID piece, String user) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Failure(Refusal error) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Refusal(String code, String text) {
    }
}
