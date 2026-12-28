package com.solesonic.service.video;

import com.openai.client.OpenAIClient;
import com.solesonic.config.openai.VideoOpenAiConfig;
import com.solesonic.exception.video.VideoGenerationException;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.video.VideoGenerationErrorCode;
import com.solesonic.model.video.VideoStatus;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LiteLlmVideoClientTest {

    private static final String MODEL = "solesonic-video";
    private static final LlmApiKey LLM_API_KEY = new LlmApiKey("user-key-0001");
    private static final byte[] CLIP = {0, 0, 0, 0x18, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm'};
    private static final String SESSION_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String PROVIDER_ID = "video_bGl0ZWxsbTp0ZXN0";

    private final AtomicReference<String> method = new AtomicReference<>();
    private final AtomicReference<String> requestedPath = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<String> sessionHeader = new AtomicReference<>();
    private final AtomicReference<String> contentType = new AtomicReference<>();
    private final AtomicReference<String> requestBody = new AtomicReference<>();
    private final AtomicReference<Integer> responseStatus = new AtomicReference<>(200);
    private final AtomicReference<String> responseContentType = new AtomicReference<>("application/json");
    private final AtomicReference<byte[]> responseBody = new AtomicReference<>(video("queued", 0, null));

    private HttpServer httpServer;
    private OpenAIClient openAiClient;
    private LiteLlmVideoClient liteLlmVideoClient;

    @TempDir
    private Path tempDir;

    @BeforeEach
    void setUp() throws IOException {
        httpServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        httpServer.createContext("/", exchange -> {
            method.set(exchange.getRequestMethod());
            requestedPath.set(exchange.getRequestURI().getPath());
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            sessionHeader.set(exchange.getRequestHeaders().getFirst("x-litellm-session-id"));
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1));

            byte[] body = responseBody.get();
            exchange.getResponseHeaders().add("Content-Type", responseContentType.get());
            exchange.sendResponseHeaders(responseStatus.get(), body.length);

            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        httpServer.start();

        openAiClient = new VideoOpenAiConfig().videoOpenAiClient("service-key",
                "http://localhost:" + httpServer.getAddress().getPort() + "/v1", Duration.ofSeconds(5), List.of());
        liteLlmVideoClient = new LiteLlmVideoClient(openAiClient, MODEL);
    }

    @AfterEach
    void tearDown() {
        openAiClient.close();
        httpServer.stop(0);
    }

    @Test
    void createPostsMultipartWithTheUsersKeyLengthAndUser() {
        LiteLlmVideoClient.ProviderVideo providerVideo =
                liteLlmVideoClient.create("waves on a beach", 7, "1280x720", null, LLM_API_KEY, "jdoe", SESSION_ID);

        assertThat(method.get()).isEqualTo("POST");
        assertThat(requestedPath.get()).isEqualTo("/v1/videos");
        assertThat(authorization.get()).isEqualTo("Bearer user-key-0001");
        assertThat(contentType.get()).startsWith("multipart/form-data");
        assertThat(requestBody.get())
                .contains("name=\"model\"").contains(MODEL)
                .contains("name=\"prompt\"").contains("waves on a beach")
                .contains("name=\"seconds\"")
                .contains("name=\"size\"").contains("1280x720")
                .contains("name=\"user\"").contains("jdoe")
                .contains("name=\"solesonic_session_id\"").contains(SESSION_ID)
                .doesNotContain("input_reference");
        assertThat(sessionHeader.get()).isEqualTo(SESSION_ID);
        assertThat(providerVideo).isEqualTo(new LiteLlmVideoClient.ProviderVideo(PROVIDER_ID, VideoStatus.QUEUED, 0, null));
    }

    @Test
    void createSendsTheFirstFrameAsInputReference() {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};

        liteLlmVideoClient.create("she turns", 5, "1280x720", new LiteLlmVideoClient.FirstFrame(png, "image/png"), LLM_API_KEY, "jdoe", SESSION_ID);

        assertThat(requestBody.get()).contains("name=\"input_reference\"; filename=\"first-frame.png\"").contains("image/png");
    }

    @Test
    void retrieveReadsStatusProgressAndError() {
        responseBody.set(video("failed", 50, "generation_timeout"));

        LiteLlmVideoClient.ProviderVideo providerVideo = liteLlmVideoClient.retrieve(PROVIDER_ID, LLM_API_KEY, SESSION_ID);

        assertThat(method.get()).isEqualTo("GET");
        assertThat(sessionHeader.get()).isEqualTo(SESSION_ID);
        assertThat(requestedPath.get()).isEqualTo("/v1/videos/" + PROVIDER_ID);
        assertThat(authorization.get()).isEqualTo("Bearer user-key-0001");
        assertThat(providerVideo.status()).isEqualTo(VideoStatus.FAILED);
        assertThat(providerVideo.progress()).isEqualTo(50);
        assertThat(providerVideo.errorCode()).isEqualTo("generation_timeout");
    }

    @Test
    void downloadToStreamsTheClipIntoPlace() throws IOException {
        responseContentType.set("video/mp4");
        responseBody.set(CLIP);
        Path target = tempDir.resolve("clip.mp4");

        liteLlmVideoClient.downloadTo(PROVIDER_ID, LLM_API_KEY, target, SESSION_ID);

        assertThat(requestedPath.get()).isEqualTo("/v1/videos/" + PROVIDER_ID + "/content");
        assertThat(sessionHeader.get()).isEqualTo(SESSION_ID);
        assertThat(Files.readAllBytes(target)).isEqualTo(CLIP);
        try (var files = Files.list(tempDir)) {
            assertThat(files).containsExactly(target);
        }
    }

    @ParameterizedTest
    @CsvSource({
            "401, '{\"error\":{\"message\":\"bad key\"}}', FORBIDDEN",
            "429, '{\"error\":{\"message\":\"slow down\"}}', RATE_LIMITED",
            "400, '{\"error\":{\"message\":\"Invalid seconds\",\"param\":\"seconds\"}}', INVALID_DURATION",
            "400, '{\"error\":{\"message\":\"Invalid input_reference\"}}', INVALID_REFERENCE_IMAGE",
            "503, '{\"error\":{\"message\":\"down\"}}', BACKEND_UNAVAILABLE",
            "500, '{\"error\":{\"message\":\"boom\"}}', INTERNAL"
    })
    void mapsRefusalsToErrorCodes(int status, String body, VideoGenerationErrorCode errorCode) {
        responseStatus.set(status);
        responseBody.set(body.getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> liteLlmVideoClient.create("x", 5, "1280x720", null, LLM_API_KEY, "jdoe", SESSION_ID))
                .isInstanceOfSatisfying(VideoGenerationException.class,
                        exception -> assertThat(exception.getErrorCode()).isEqualTo(errorCode));
    }

    @Test
    void mapsAnUnreachableServiceToUnavailable() {
        httpServer.stop(0);

        assertThatThrownBy(() -> liteLlmVideoClient.retrieve(PROVIDER_ID, LLM_API_KEY, null))
                .isInstanceOfSatisfying(VideoGenerationException.class,
                        exception -> assertThat(exception.getErrorCode()).isEqualTo(VideoGenerationErrorCode.BACKEND_UNAVAILABLE));
    }

    private static byte[] video(String status, int progress, String errorCode) {
        String error = errorCode == null ? "null" : "{\"code\":\"" + errorCode + "\",\"message\":\"x\"}";

        return """
                {"id":"%s","object":"video","model":"%s","status":"%s","progress":%d,"created_at":1765000000,
                 "completed_at":null,"expires_at":null,"seconds":"7","size":"1280x720","remixed_from_video_id":null,"error":%s}"""
                .formatted(PROVIDER_ID, MODEL, status, progress, error).getBytes(StandardCharsets.UTF_8);
    }
}
