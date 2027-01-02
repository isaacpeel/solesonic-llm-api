package com.solesonic.service.model3d;

import com.solesonic.api.model3d.Model3dController;
import com.solesonic.exception.model3d.Model3dServiceException;
import com.solesonic.model.llm.LlmApiKey;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The client, and the controller that passes a user's request on, against a stand-in for the service in this process.
 */
class Model3dServiceClientTest {

    private record Request(String method, String uri, String authorization, String body) {
    }

    private final UUID id = UUID.randomUUID();
    private final List<Request> requests = new ArrayList<>();
    private HttpServer server;
    private Model3dServiceClient model3dServiceClient;
    private int status = 200;
    private String answer = "{}";

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                    exchange.getRequestHeaders().getFirst("Authorization"), new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            byte[] body = answer.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.getResponseHeaders().add("Cache-Control", "no-store");
            exchange.getResponseHeaders().add("X-Internal", "yes");
            exchange.sendResponseHeaders(status, status == 204 ? -1 : body.length);

            if (status != 204) {
                exchange.getResponseBody().write(body);
            }

            exchange.close();
        });
        server.start();

        String uri = "http://localhost:" + server.getAddress().getPort();
        model3dServiceClient = new Model3dServiceClient(RestClient.builder(), uri, "shared", uri + "/litellm", Duration.ofSeconds(5));
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void anOrderGoesToTheServiceAndItsFilesAsBase64() {
        answer = "{\"id\": \"%s\", \"pieces\": [{\"modelId\": \"%s\", \"model\": \"solesonic-3d-part\"}]}".formatted(id, id);

        Model3dServiceClient.Order order = model3dServiceClient.order(new Model3dServiceClient.OrderRequest(id, "ada", id, Map.of("kind", "part"),
                List.of(new Model3dServiceClient.Attachment(id, "image/png", new byte[]{1, 2, 3}))));

        assertThat(order.pieces()).containsExactly(new Model3dServiceClient.Piece(id, "solesonic-3d-part"));
        assertThat(requests.getFirst()).returns("/v1/orders", Request::uri).returns("Bearer shared", Request::authorization);
        assertThat(requests.getFirst().body()).contains("\"data\":\"AQID\"").contains("\"order\":{\"kind\":\"part\"}").contains("\"contentType\":\"image/png\"");
    }

    @Test
    void picturesForTheExpertGoToTheServiceAsBase64() {
        answer = "{\"id\": \"%s\", \"used\": 1}".formatted(id);

        assertThat(model3dServiceClient.keepPictures(List.of(new byte[]{1, 2, 3}))).isEqualTo(id);
        assertThat(requests.getFirst()).returns("/v1/pictures", Request::uri).returns("Bearer shared", Request::authorization)
                .returns("{\"kind\":\"part\",\"images\":[\"AQID\"]}", Request::body);
    }

    @Test
    void aPieceIsStartedThroughLiteLlmOnTheUsersKey() {
        LlmApiKey llmApiKey = mock(LlmApiKey.class);
        when(llmApiKey.bearer()).thenReturn("Bearer sk-user");

        model3dServiceClient.start(new Model3dServiceClient.Piece(id, "solesonic-3d-part"), "ada", llmApiKey);

        assertThat(requests.getFirst()).returns("/litellm/images/generations", Request::uri).returns("Bearer sk-user", Request::authorization);
        assertThat(requests.getFirst().body()).contains("\"piece\":\"" + id + "\"").contains("\"model\":\"solesonic-3d-part\"");
    }

    @Test
    void aRefusalCarriesTheServicesTextForTheUser() {
        status = 400;
        answer = "{\"error\": {\"code\": \"invalid_size\", \"message\": \"invalid_size: x\", \"text\": \"That size is not available.\"}}";

        assertThatThrownBy(() -> model3dServiceClient.orderState(id)).isInstanceOfSatisfying(Model3dServiceException.class,
                refused -> assertThat(refused.getUserMessage()).isEqualTo("That size is not available."));

        status = 502;
        answer = "<html>";
        assertThatThrownBy(() -> model3dServiceClient.orderState(id)).isInstanceOfSatisfying(Model3dServiceException.class,
                failed -> assertThat(failed.getUserMessage()).isNull());
    }

    @Test
    void modelsAreAskedForByIdAndDeletingOneThatIsGoneIsFine() {
        UUID other = UUID.randomUUID();
        answer = "[{\"modelId\": \"%s\", \"notes\": []}]".formatted(id);

        assertThat(model3dServiceClient.models(List.of(id, other))).containsExactly(Map.of("modelId", id.toString(), "notes", List.of()));
        assertThat(requests.getFirst().uri()).isEqualTo("/v1/3d-models?id=%s&id=%s".formatted(id, other));

        status = 404;
        answer = "{}";
        model3dServiceClient.delete(id);
        assertThat(requests.getLast()).returns("DELETE", Request::method).returns("/v1/3d-models/" + id, Request::uri);
    }

    @Test
    void eventsAreRead() {
        answer = "[{\"id\": 7, \"event\": \"deleted\", \"modelId\": \"%s\", \"chatId\": \"%s\", \"userId\": \"%s\", \"model\": null}]".formatted(id, id, id);

        assertThat(model3dServiceClient.events()).containsExactly(new Model3dServiceClient.Event(7, "deleted", id, id, id, null));
    }

    private MockHttpServletResponse browse(String method, String path, String query, byte[] body) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/izzybot" + path);
        request.setContextPath("/izzybot");
        request.setQueryString(query);
        MockHttpServletResponse response = new MockHttpServletResponse();
        new Model3dController(model3dServiceClient).passOn(request, response, "Bearer user-token", body);
        return response;
    }

    @Test
    void aUsersRequestGoesOnWithTheirOwnTokenAndNeverTheSharedOne() throws IOException {
        answer = "{\"name\": \"Shelf\"}";

        MockHttpServletResponse response = browse("PATCH", "/3d-models/" + id, null, "{\"name\": \"Shelf\"}".getBytes(StandardCharsets.UTF_8));

        assertThat(requests).containsExactly(new Request("PATCH", "/3d-models/" + id, "Bearer user-token", "{\"name\": \"Shelf\"}"));
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentAsString()).isEqualTo(answer);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(response.getHeader("X-Internal")).isNull();

        browse("GET", "/3d-models/admin", "page=0&username=a%20b", null);
        assertThat(requests.getLast().uri()).isEqualTo("/3d-models/admin?page=0&username=a%20b");
    }

    @Test
    void theServicesRefusalReachesTheUserAsItIs() {
        status = 404;
        assertThat(browse("GET", "/3d-models/" + id + "/metadata", null, null).getStatus()).isEqualTo(404);

        status = 204;
        assertThat(browse("DELETE", "/3d-models/" + id, null, null).getStatus()).isEqualTo(204);
    }

    @Test
    void whileTheServiceIsDownTheUserIsToldSo() {
        server.stop(0);

        assertThatThrownBy(() -> browse("GET", "/3d-models", null, null)).isInstanceOfSatisfying(ResponseStatusException.class,
                unavailable -> assertThat(unavailable.getStatusCode().value()).isEqualTo(503));
    }
}
