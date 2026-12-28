package com.solesonic.service.model3d;

import com.solesonic.exception.model3d.Model3dGenerationException;
import com.solesonic.model.llm.LlmApiKey;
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
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class Model3dServiceClientTest {

    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-0000000000d1");
    private static final UUID PICTURES_ID = UUID.fromString("00000000-0000-0000-0000-0000000000d2");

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
                "secret", "http://localhost:" + httpServer.getAddress().getPort() + "/v1", Duration.ofSeconds(5));
    }

    @AfterEach
    void tearDown() {
        httpServer.stop(0);
    }

    @Test
    void createsAJobThroughLiteLlmAsAnImageOnTheUsersKey() {
        answer = """
                {"created": 1, "data": [{"url": "%s", "b64_json": null}]}""".formatted(ID);

        Model3dServiceClient.ProviderModel providerModel =
                model3dServiceClient.create(Model3dKind.SCULPT, "a dragón", 120, PICTURES_ID, "ada", new LlmApiKey("sk-ada"));

        assertThat(providerModel.id()).isEqualTo(ID);
        assertThat(providerModel.modelStatus()).isEqualTo(Model3dStatus.QUEUED);
        assertThat(request).isEqualTo("POST /v1/images/generations");
        assertThat(authorization).isEqualTo("Bearer sk-ada");
        assertThat(body).contains("\"model\":\"solesonic-3d-sculpt\"").contains("a dragón").contains("\"size_mm\":120")
                .contains("\"user\":\"ada\"").contains("\"pictures\":\"" + PICTURES_ID + "\"");
    }

    @Test
    void uploadsPicturesDirectlyAsBase64() {
        answer = """
                {"id": "%s", "used": 1}""".formatted(PICTURES_ID);

        assertThat(model3dServiceClient.uploadPictures(Model3dKind.SCULPT,
                List.of("PNG".getBytes(StandardCharsets.UTF_8), "JPG".getBytes(StandardCharsets.UTF_8))))
                .isEqualTo(new Model3dServiceClient.Pictures(PICTURES_ID, 1));
        assertThat(request).isEqualTo("POST /v1/pictures");
        assertThat(authorization).isEqualTo("Bearer secret");
        assertThat(body).contains("\"kind\":\"sculpt\"").contains("\"images\":[\"UE5H\",\"SlBH\"]");
    }

    @Test
    void uploadsAModelDirectlyAndOrdersItsChangeAsAPart() {
        answer = """
                {"id": "%s"}""".formatted(ID);
        assertThat(model3dServiceClient.upload("solid".getBytes(StandardCharsets.UTF_8), Model3dFormat.THREE_MF)).isEqualTo(ID);
        assertThat(request).isEqualTo("POST /v1/sources?format=3mf");
        assertThat(authorization).isEqualTo("Bearer secret");
        assertThat(body).isEqualTo("solid");

        answer = """
                {"data": [{"url": "%s"}]}""".formatted(ID);
        model3dServiceClient.createEdit("Remove the cord", ID, null, "ada", new LlmApiKey("sk-ada"));
        assertThat(request).isEqualTo("POST /v1/images/generations");
        assertThat(authorization).isEqualTo("Bearer sk-ada");
        assertThat(body).contains("\"model\":\"solesonic-3d-part\"").contains("\"source\":\"" + ID + "\"").doesNotContain("size_mm").doesNotContain("pictures");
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
        assertThat(authorization).isEqualTo("Bearer secret");
    }

    @Test
    void mapsRefusalsOntoCodesAndWritesNoFile() {
        answer = """
                {"error": {"code": "400", "message": "litellm.BadRequestError: OpenAIException - invalid_image: x"}}""";
        fails(400, Model3dErrorCode.INVALID_REFERENCE_IMAGE);
        answer = """
                {"error": {"code": "different_objects", "message": "different_objects: The pictures show different objects."}}""";
        fails(400, Model3dErrorCode.DIFFERENT_OBJECTS);
        answer = """
                {"error": {"code": "invalid_source", "message": "the model is not a closed solid"}}""";
        fails(400, Model3dErrorCode.INVALID_SOURCE_MODEL);
        fails(413, Model3dErrorCode.INVALID_SOURCE_MODEL);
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
