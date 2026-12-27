package com.solesonic.service.model3d;

import com.solesonic.exception.model3d.Model3dGenerationException;
import com.solesonic.model.model3d.Model3dErrorCode;
import com.solesonic.model.model3d.Model3dFormat;
import com.solesonic.model.model3d.Model3dKind;
import com.solesonic.model.model3d.Model3dStatus;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class Model3dServiceClientTest {

    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-0000000000d1");

    private HttpServer httpServer;
    private Model3dServiceClient model3dServiceClient;
    private String request;
    private String authorization;
    private String body;
    private int status = 200;
    private String answer = "";

    @TempDir
    private Path tempDir;

    @BeforeEach
    void setUp() throws IOException {
        httpServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        httpServer.createContext("/", exchange -> {
            request = exchange.getRequestMethod() + " " + exchange.getRequestURI();
            authorization = exchange.getRequestHeaders().getFirst("Authorization");
            body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        httpServer.start();
        model3dServiceClient = new Model3dServiceClient(RestClient.builder(), "http://localhost:" + httpServer.getAddress().getPort(),
                "secret", Duration.ofSeconds(5));
    }

    @AfterEach
    void tearDown() {
        httpServer.stop(0);
    }

    @Test
    void createsAJobAsAMultipartFormWithTheSharedToken() {
        status = 202;
        answer = """
                {"id": "%s", "object": "3d_model", "status": "queued", "progress": 0, "dimensions_mm": null, "error": null}""".formatted(ID);

        Model3dServiceClient.ProviderModel providerModel =
                model3dServiceClient.create(Model3dKind.SCULPT, "a dragón", 120, "PNG".getBytes(StandardCharsets.UTF_8), "ada");

        assertThat(providerModel.id()).isEqualTo(ID);
        assertThat(providerModel.modelStatus()).isEqualTo(Model3dStatus.QUEUED);
        assertThat(request).isEqualTo("POST /v1/3d-models");
        assertThat(authorization).isEqualTo("Bearer secret");
        assertThat(body).contains("name=\"kind\"").contains("sculpt").contains("a dragón").contains("name=\"size_mm\"").contains("120")
                .contains("name=\"image\"; filename=\"reference\"").contains("PNG");
    }

    @Test
    void readsAFinishedJobAndDownloadsAFile() throws Exception {
        answer = """
                {"id": "%s", "status": "completed", "progress": 100, "dimensions_mm": [60.0, 40, 5.5]}""".formatted(ID);
        assertThat(model3dServiceClient.retrieve(ID).dimensionsMm()).containsExactly(60.0, 40.0, 5.5);

        answer = "solid";
        model3dServiceClient.downloadTo(ID, Model3dFormat.THREE_MF, tempDir.resolve("a.3mf"));

        assertThat(request).isEqualTo("GET /v1/3d-models/" + ID + "/content?format=3mf");
        assertThat(tempDir.resolve("a.3mf")).hasContent("solid");
        try (var files = Files.list(tempDir)) {
            assertThat(files).hasSize(1);
        }
    }

    @Test
    void deletesAJob() {
        status = 204;

        model3dServiceClient.delete(ID);

        assertThat(request).isEqualTo("DELETE /v1/3d-models/" + ID);
    }

    @Test
    void mapsRefusalsOntoCodesAndWritesNoFile() {
        answer = """
                {"error": {"code": "invalid_image", "message": "x"}}""";
        fails(400, Model3dErrorCode.INVALID_REFERENCE_IMAGE);
        fails(404, Model3dErrorCode.GENERATION_FAILED);
        fails(429, Model3dErrorCode.RATE_LIMITED);
        fails(401, Model3dErrorCode.BACKEND_UNAVAILABLE);
        fails(500, Model3dErrorCode.BACKEND_UNAVAILABLE);
        httpServer.stop(0);
        fails(0, Model3dErrorCode.BACKEND_UNAVAILABLE);

        assertThat(tempDir).isEmptyDirectory();
    }

    private void fails(int responseStatus, Model3dErrorCode errorCode) {
        status = responseStatus;

        assertThatThrownBy(() -> model3dServiceClient.downloadTo(ID, Model3dFormat.STL, tempDir.resolve("a.stl")))
                .isInstanceOfSatisfying(Model3dGenerationException.class,
                        exception -> assertThat(exception.getErrorCode()).isEqualTo(errorCode));
    }
}
