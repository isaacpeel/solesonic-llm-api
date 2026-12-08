package com.solesonic.config.observability;

import com.openai.client.OpenAIClientAsyncImpl;
import com.openai.client.OpenAIClientImpl;
import com.openai.core.ClientOptions;
import com.solesonic.config.openai.TracingOpenAiHttpClientConfig;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.contextpropagation.ObservationThreadLocalAccessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.http.okhttp.SpringAiOpenAiHttpClient;
import reactor.core.publisher.Hooks;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class StreamingTraceCorrelationTest {

    private static final String SSE = """
            data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"auto","choices":[{"index":0,"delta":{"role":"assistant","content":"hi"},"finish_reason":null}]}

            data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"auto","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

            data: [DONE]

            """;

    private final List<Map<String, List<String>>> receivedHeaders = new CopyOnWriteArrayList<>();
    private final List<Observation.Context> started = new CopyOnWriteArrayList<>();
    private HttpServer server;

    @BeforeEach
    void startFakeLiteLlm() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            receivedHeaders.add(Map.copyOf(exchange.getRequestHeaders()));
            byte[] body = SSE.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        Hooks.enableAutomaticContextPropagation();
    }

    @AfterEach
    void stop() {
        server.stop(0);
        Hooks.disableAutomaticContextPropagation();
    }

    @Test
    void aStreamedCallsHttpRequestIsAChildOfItsChatObservation() {
        StreamingTraceCorrelation correlation = new StreamingTraceCorrelation();
        ObservationRegistry registry = registry();
        registry.observationConfig().observationPredicate(correlation);

        stream(registry, taggedPrompt());

        Observation.Context http = only("okhttp.requests");
        assertThat(http.getParentObservation()).as("parent of the HTTP call").isNotNull();
        assertThat(http.getParentObservation().getContextView()).isSameAs(only("gen_ai.client.operation"));
        assertThat(correlation.pendingCount()).isZero();
        assertThat(receivedHeaders).singleElement()
                .satisfies(headers -> assertThat(headers.keySet()).noneMatch(StreamingTraceCorrelation.HEADER::equalsIgnoreCase));
    }

    @Test
    void withoutTheCorrelationTheStreamedRequestHasNoParent() {
        stream(registry(), taggedPrompt());

        assertThat(only("okhttp.requests").getParentObservation()).isNull();
    }

    @Test
    void anUntaggedCallIsLeftAlone() {
        StreamingTraceCorrelation correlation = new StreamingTraceCorrelation();
        ObservationRegistry registry = registry();
        registry.observationConfig().observationPredicate(correlation);

        stream(registry, new Prompt("hello", OpenAiChatOptions.builder().model("auto").build()));

        assertThat(only("okhttp.requests").getParentObservation()).isNull();
        assertThat(correlation.pendingCount()).isZero();
    }

    @Test
    void eachRoundGetsItsOwnIdAndKeepsTheOtherHeaders() {
        Prompt prompt = new Prompt("hello", OpenAiChatOptions.builder().model("auto").customHeaders(Map.of("x-other", "1")).build());
        ChatClientRequest request = new ChatClientRequest(prompt, Map.of());

        OpenAiChatOptions first = (OpenAiChatOptions) StreamingTraceCorrelationAdvisor.tagged(request).prompt().getOptions();
        OpenAiChatOptions second = (OpenAiChatOptions) StreamingTraceCorrelationAdvisor.tagged(request).prompt().getOptions();

        assertThat(first.getCustomHeaders()).containsEntry("x-other", "1").containsKey(StreamingTraceCorrelation.HEADER);
        assertThat(first.getCustomHeaders().get(StreamingTraceCorrelation.HEADER))
                .isNotEqualTo(second.getCustomHeaders().get(StreamingTraceCorrelation.HEADER));
        assertThat(((OpenAiChatOptions) prompt.getOptions()).getCustomHeaders()).doesNotContainKey(StreamingTraceCorrelation.HEADER);
    }

    private Prompt taggedPrompt() {
        Prompt prompt = new Prompt("hello", OpenAiChatOptions.builder().model("auto").build());
        return StreamingTraceCorrelationAdvisor.tagged(new ChatClientRequest(prompt, Map.of())).prompt();
    }

    private ObservationRegistry registry() {
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(new ObservationHandler<>() {
            @Override
            public void onStart(Observation.Context context) {
                started.add(context);
            }

            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }
        });
        return registry;
    }

    private void stream(ObservationRegistry registry, Prompt prompt) {
        Observation request = Observation.start("request", registry);
        chatModel(registry).stream(prompt)
                .contextWrite(context -> context.put(ObservationThreadLocalAccessor.KEY, request))
                .blockLast(Duration.ofSeconds(10));
        request.stop();
    }

    private Observation.Context only(String name) {
        return started.stream().filter(context -> name.equals(context.getName())).reduce((a, b) -> {
            throw new AssertionError("more than one " + name);
        }).orElseThrow(() -> new AssertionError("no " + name + " in " + started.stream().map(Observation.Context::getName).toList()));
    }

    private OpenAiChatModel chatModel(ObservationRegistry registry) {
        SpringAiOpenAiHttpClient.Builder httpClientBuilder = SpringAiOpenAiHttpClient.builder().timeout(Duration.ofSeconds(10));
        new TracingOpenAiHttpClientConfig().tracingOpenAiHttpClientCustomizer(registry).customize(httpClientBuilder);

        ClientOptions clientOptions = ClientOptions.builder()
                .httpClient(httpClientBuilder.build())
                .baseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1")
                .apiKey("test")
                .build();

        return OpenAiChatModel.builder()
                .openAiClient(new OpenAIClientImpl(clientOptions))
                .openAiClientAsync(new OpenAIClientAsyncImpl(clientOptions))
                .options(OpenAiChatOptions.builder().model("auto").build())
                .observationRegistry(registry)
                .build();
    }
}
