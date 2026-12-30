package com.solesonic.mcp.client;

import com.solesonic.service.chat.events.ToolActivityReporter;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.ServerCapabilities;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.client.webflux.transport.WebClientStreamableHttpTransport;
import org.springframework.ai.mcp.server.webflux.transport.WebFluxStreamableServerTransportProvider;
import org.springframework.http.server.reactive.ReactorHttpHandlerAdapter;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.server.RouterFunctions;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/** The real MCP client against a real server in this process, which is stopped and replaced as a deploy does. */
class McpServerRestartTest {

    private final CountDownLatch slowCallArrived = new CountDownLatch(1);
    private final CountDownLatch endSlowCall = new CountDownLatch(1);
    private DisposableServer server;
    private McpSyncClient client;
    private McpIdentityProvider provider;
    private McpConnectionKeeper keeper;

    @BeforeEach
    void connect() {
        startServer(0, "old", "slow");
        client = McpClient.sync(WebClientStreamableHttpTransport.builder(WebClient.builder().baseUrl("http://127.0.0.1:" + server.port()))
                .endpoint("/mcp").build()).requestTimeout(Duration.ofSeconds(30)).build();
        provider = newProvider();
        keeper = new McpConnectionKeeper(provider, Duration.ofSeconds(5));
    }

    @AfterEach
    void stop() {
        endSlowCall.countDown();
        client.close();
        stopServer();
    }

    private McpIdentityProvider newProvider() {
        return new McpIdentityProvider(client, mock(JwtDecoder.class), mock(JwtAuthenticationConverter.class), mock(ToolActivityReporter.class));
    }

    private void startServer(int port, String... tools) {
        WebFluxStreamableServerTransportProvider transport = WebFluxStreamableServerTransportProvider.builder().messageEndpoint("/mcp").build();
        McpServer.sync(transport).serverInfo("test", "1").capabilities(ServerCapabilities.builder().tools(true).build())
                .tools(Arrays.stream(tools).map(this::tool).toList())
                .build();
        server = HttpServer.create().host("127.0.0.1").port(port)
                .handle(new ReactorHttpHandlerAdapter(RouterFunctions.toHttpHandler(transport.getRouterFunction())))
                .bindNow();
    }

    private SyncToolSpecification tool(String name) {
        return SyncToolSpecification.builder()
                .tool(Tool.builder(name, Map.of("type", "object")).description(name).build())
                .callHandler((_, _) -> {
                    if ("slow".equals(name)) {
                        slowCallArrived.countDown();
                        try {
                            endSlowCall.await(20, TimeUnit.SECONDS);
                        } catch (InterruptedException stopped) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return CallToolResult.builder().addTextContent(name).build();
                })
                .build();
    }

    private void stopServer() {
        server.disposeNow(Duration.ofMillis(50));
    }

    private boolean calls(String tool) {
        return !Boolean.TRUE.equals(client.callTool(CallToolRequest.builder(tool).build()).isError());
    }

    @Test
    void afterARestartTheFirstCallOfAUserWorks_andTheNewToolsAreThere() {
        int port = server.port();
        keeper.check();

        stopServer();
        keeper.check();
        assertThat(provider.tools()).as("kept while the server is away").extracting(Tool::name).containsExactly("old", "slow");

        startServer(port, "old", "new");
        keeper.check();

        assertThat(calls("new")).isTrue();
        assertThat(provider.tools()).extracting(Tool::name).containsExactly("old", "new");
    }

    @Test
    void aCallCutOffByTheRestartFailsWithTheNextCheckInsteadOfWaitingForItsTimeout() throws Exception {
        int port = server.port();
        CompletableFuture<Boolean> cutOff = CompletableFuture.supplyAsync(() -> calls("slow"));
        assertThat(slowCallArrived.await(5, TimeUnit.SECONDS)).isTrue();

        stopServer();
        startServer(port, "old", "slow");
        keeper.check();

        assertThatThrownBy(() -> cutOff.get(5, TimeUnit.SECONDS)).hasMessageContaining("terminated");
    }

    @Test
    void theApplicationStartsWhileTheServerIsAway_andFindsTheToolsLater() {
        int port = server.port();
        client.close();
        stopServer();
        client = McpClient.sync(WebClientStreamableHttpTransport.builder(WebClient.builder().baseUrl("http://127.0.0.1:" + port))
                .endpoint("/mcp").build()).build();
        provider = newProvider();
        keeper = new McpConnectionKeeper(provider, Duration.ofSeconds(5));
        assertThat(provider.tools()).isEmpty();
        keeper.check();

        startServer(port, "old");
        keeper.check();

        assertThat(provider.tools()).extracting(Tool::name).containsExactly("old");
    }
}
