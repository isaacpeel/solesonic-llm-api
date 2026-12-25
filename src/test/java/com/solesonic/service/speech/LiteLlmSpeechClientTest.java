package com.solesonic.service.speech;

import com.openai.client.OpenAIClient;
import com.solesonic.config.openai.SpeechOpenAiConfig;
import com.solesonic.exception.speech.SpeechException;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.speech.SpeechErrorCode;
import com.solesonic.service.llm.UserLlmKeyInterceptor;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Against a real local endpoint, because the contract is the wire: the voice, model and speed no
 * browser can choose, the user's key, and how each upstream failure is reported.
 */
@ExtendWith(OutputCaptureExtension.class)
class LiteLlmSpeechClientTest {

    private static final LlmApiKey LLM_API_KEY = new LlmApiKey("user-key-0001");
    private static final byte[] MP3_BYTES = {'I', 'D', '3', (byte) 0xFF, (byte) 0xFB, 0x00};
    private static final String TEXT = "The quick brown fox.";

    private final AtomicReference<String> requestedPath = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<String> requestBody = new AtomicReference<>();
    private final AtomicReference<Integer> responseStatus = new AtomicReference<>(200);
    private final AtomicReference<byte[]> responseBody = new AtomicReference<>(MP3_BYTES);
    private final AtomicReference<Duration> responseDelay = new AtomicReference<>(Duration.ZERO);
    private final AtomicInteger requests = new AtomicInteger();

    private HttpServer httpServer;
    private OpenAIClient openAiClient;
    private LiteLlmSpeechClient liteLlmSpeechClient;

    @BeforeEach
    void setUp() throws IOException {
        httpServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        httpServer.createContext("/", exchange -> {
            requests.incrementAndGet();
            requestedPath.set(exchange.getRequestURI().getPath());
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));

            try {
                Thread.sleep(responseDelay.get());
            } catch (InterruptedException interruptedException) {
                Thread.currentThread().interrupt();
            }

            byte[] body = responseBody.get();
            exchange.getResponseHeaders().add("Content-Type", responseStatus.get() == 200 ? "audio/mpeg" : "application/json");
            exchange.sendResponseHeaders(responseStatus.get(), body.length == 0 ? -1 : body.length);

            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        httpServer.start();

        openAiClient = client(httpServer.getAddress().getPort(), Duration.ofSeconds(5));
        liteLlmSpeechClient = speechClient(openAiClient);
    }

    @AfterEach
    void tearDown() {
        openAiClient.close();
        httpServer.stop(0);
    }

    @Test
    void speak_sendsTheConfiguredModelAndVoiceOnTheUsersKeyAndReturnsTheClip() {
        byte[] clip = liteLlmSpeechClient.speak(TEXT, LLM_API_KEY);

        assertThat(clip).isEqualTo(MP3_BYTES);
        assertThat(requestedPath.get()).isEqualTo("/v1/audio/speech");
        assertThat(authorization.get()).isEqualTo("Bearer user-key-0001");
        assertThat(requestBody.get())
                .contains("\"model\":\"solesonic-speech\"")
                .contains("\"voice\":\"af_heart\"")
                .contains("\"input\":\"" + TEXT + "\"")
                .contains("\"response_format\":\"mp3\"")
                .contains("\"speed\":1.0");
    }

    @Test
    void aCallThatForgetsTheUsersKeyIsRefusedBeforeItLeaves() {
        assertThatThrownBy(() -> openAiClient.models().list()).isInstanceOf(RuntimeException.class);

        assertThat(requests).hasValue(0);
    }

    @ParameterizedTest
    @CsvSource({"401, FORBIDDEN", "403, FORBIDDEN", "429, RATE_LIMITED", "504, TIMEOUT",
            "400, UNAVAILABLE", "404, UNAVAILABLE", "500, UNAVAILABLE", "502, UNAVAILABLE", "503, UNAVAILABLE"})
    void speak_mapsEachUpstreamFailureOnceAndLogsNoText(int status, SpeechErrorCode expected, CapturedOutput output) {
        responseStatus.set(status);
        responseBody.set(("{\"error\":{\"message\":\"failed on 10.0.0.7 for: " + TEXT + "\",\"type\":null,\"param\":null,\"code\":\"x\"}}")
                .getBytes(StandardCharsets.UTF_8));

        assertFails(liteLlmSpeechClient, expected);

        assertThat(requests).hasValue(1);
        assertThat(output).doesNotContain("quick brown");
    }

    /** Apart from the others because OkHttp itself repeats a request that is answered with {@code 408}. */
    @Test
    void speak_aRequestTimeoutStatusIsATimeout() {
        responseStatus.set(408);

        assertFails(liteLlmSpeechClient, SpeechErrorCode.TIMEOUT);
    }

    @Test
    void speak_anEmptyClipIsAFailure() {
        responseBody.set(new byte[0]);

        assertFails(liteLlmSpeechClient, SpeechErrorCode.UNAVAILABLE);
    }

    @Test
    void speak_aRefusedConnectionIsUnavailable() throws IOException {
        int closedPort;

        try (ServerSocket serverSocket = new ServerSocket(0)) {
            closedPort = serverSocket.getLocalPort();
        }

        OpenAIClient unreachable = client(closedPort, Duration.ofSeconds(5));

        try {
            assertFails(speechClient(unreachable), SpeechErrorCode.UNAVAILABLE);
        } finally {
            unreachable.close();
        }
    }

    @Test
    void speak_aReadTimeoutIsATimeout() {
        responseDelay.set(Duration.ofSeconds(2));
        OpenAIClient impatient = client(httpServer.getAddress().getPort(), Duration.ofMillis(300));

        try {
            assertFails(speechClient(impatient), SpeechErrorCode.TIMEOUT);
        } finally {
            impatient.close();
        }
    }

    private static void assertFails(LiteLlmSpeechClient speechClient, SpeechErrorCode expected) {
        assertThatThrownBy(() -> speechClient.speak(TEXT, LLM_API_KEY))
                .isInstanceOfSatisfying(SpeechException.class, speechException -> {
                    assertThat(speechException.getErrorCode()).isEqualTo(expected);
                    assertThat(speechException.getMessage()).isEqualTo(expected.userMessage());
                });
    }

    private static LiteLlmSpeechClient speechClient(OpenAIClient openAiClient) {
        return new LiteLlmSpeechClient(openAiClient, "solesonic-speech", "af_heart");
    }

    private static OpenAIClient client(int port, Duration readTimeout) {
        return new SpeechOpenAiConfig().speechOpenAiClient("service-key", "http://localhost:" + port + "/v1", readTimeout,
                List.of(builder -> builder.interceptor(new UserLlmKeyInterceptor(new LlmApiKey("service-key")))));
    }
}
