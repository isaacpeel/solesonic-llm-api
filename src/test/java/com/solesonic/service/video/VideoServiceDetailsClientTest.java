package com.solesonic.service.video;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class VideoServiceDetailsClientTest {

    private static final String SERVICE_ID = "video_c92771e764d44dee9fb6a2780a638099";
    private static final String WRAPPED = "video_" + Base64.getEncoder().encodeToString(
            ("litellm:custom_llm_provider:openai;model_id:solesonic-video;video_id:" + SERVICE_ID + ";deployment_id:x")
                    .getBytes(StandardCharsets.UTF_8));
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x00};

    private final AtomicReference<String> requestedPath = new AtomicReference<>();
    private final AtomicReference<String> requestedQuery = new AtomicReference<>();
    private final AtomicReference<Integer> responseStatus = new AtomicReference<>(200);
    private final AtomicReference<String> responseContentType = new AtomicReference<>("image/jpeg");
    private final AtomicReference<byte[]> responseBody = new AtomicReference<>(JPEG);

    private HttpServer httpServer;
    private VideoServiceDetailsClient videoServiceDetailsClient;

    @TempDir
    private Path tempDir;

    @BeforeEach
    void setUp() throws IOException {
        httpServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        httpServer.createContext("/", exchange -> {
            requestedPath.set(exchange.getRequestURI().getPath());
            requestedQuery.set(exchange.getRequestURI().getQuery());

            byte[] body = responseBody.get();
            exchange.getResponseHeaders().add("Content-Type", responseContentType.get());
            exchange.sendResponseHeaders(responseStatus.get(), body.length);

            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        httpServer.start();

        videoServiceDetailsClient = new VideoServiceDetailsClient(RestClient.builder(),
                "http://localhost:" + httpServer.getAddress().getPort());
    }

    @AfterEach
    void tearDown() {
        httpServer.stop(0);
    }

    @Test
    void findsTheServicesIdInsideLiteLlmsId() {
        assertThat(VideoServiceDetailsClient.serviceId(WRAPPED)).contains(SERVICE_ID);
    }

    @Test
    void ignoresIdsInAnyOtherShape() {
        assertThat(VideoServiceDetailsClient.serviceId(null)).isEmpty();
        assertThat(VideoServiceDetailsClient.serviceId("video_not-base64!")).isEmpty();
        assertThat(VideoServiceDetailsClient.serviceId("video_" + Base64.getEncoder().encodeToString("nothing here".getBytes(StandardCharsets.UTF_8)))).isEmpty();
        assertThat(VideoServiceDetailsClient.serviceId("abc")).isEmpty();
    }

    @Test
    void readsTheLiveProgressAndItsMessageFromTheServiceDirectly() {
        responseContentType.set("application/json");
        responseBody.set("""
                {"id": "%s", "status": "in_progress", "progress": 37,
                 "progress_message": "Segment 2 of 3: Rendering, step 8 of 20"}""".formatted(SERVICE_ID).getBytes(StandardCharsets.UTF_8));

        assertThat(videoServiceDetailsClient.progress(WRAPPED))
                .contains(new VideoServiceDetailsClient.LiveProgress(37, "Segment 2 of 3: Rendering, step 8 of 20"));
        assertThat(requestedPath.get()).isEqualTo("/v1/videos/" + SERVICE_ID);
    }

    @Test
    void readsNoProgressWhenTheServiceFails() {
        responseStatus.set(503);
        responseContentType.set("application/json");
        responseBody.set("{}".getBytes(StandardCharsets.UTF_8));

        assertThat(videoServiceDetailsClient.progress(WRAPPED)).isEmpty();
        assertThat(videoServiceDetailsClient.progress("abc")).isEmpty();
    }

    @Test
    void fetchesTheThumbnailVariantFromTheServiceDirectly() throws IOException {
        Path target = tempDir.resolve("video.thumbnail");

        assertThat(videoServiceDetailsClient.downloadThumbnailTo(WRAPPED, target)).contains("image/jpeg");

        assertThat(requestedPath.get()).isEqualTo("/v1/videos/" + SERVICE_ID + "/content");
        assertThat(requestedQuery.get()).isEqualTo("variant=thumbnail");
        assertThat(Files.readAllBytes(target)).isEqualTo(JPEG);
        try (var files = Files.list(tempDir)) {
            assertThat(files).containsExactly(target);
        }
    }

    @Test
    void refusesAnAnswerThatIsNotAnImage() {
        responseContentType.set("video/mp4");
        responseBody.set(new byte[]{0, 0, 0, 0x18, 'f', 't', 'y', 'p'});
        Path target = tempDir.resolve("video.thumbnail");

        assertThat(videoServiceDetailsClient.downloadThumbnailTo(WRAPPED, target)).isEmpty();
        assertThat(target).doesNotExist();
    }

    @Test
    void answersEmptyWhenTheServiceHasNoThumbnail() {
        responseStatus.set(404);
        responseContentType.set("application/json");
        responseBody.set("{\"error\":{\"message\":\"not found\"}}".getBytes(StandardCharsets.UTF_8));
        Path target = tempDir.resolve("video.thumbnail");

        assertThat(videoServiceDetailsClient.downloadThumbnailTo(WRAPPED, target)).isEmpty();
        assertThat(target).doesNotExist();
    }

    @Test
    void asksNothingForAnIdItCannotUnwrap() {
        assertThat(videoServiceDetailsClient.downloadThumbnailTo("abc", tempDir.resolve("x"))).isEmpty();
        assertThat(requestedPath.get()).isNull();
    }
}
