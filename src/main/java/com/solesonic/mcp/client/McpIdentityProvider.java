package com.solesonic.mcp.client;

import com.solesonic.service.chat.events.ToolActivityReporter;
import com.solesonic.tools.ActivityReportingToolCallback;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import org.jspecify.annotations.NullMarked;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.SyncMcpToolCallback;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * A ToolCallbackProvider that wraps MCP tools with security context propagation.
 * This ensures that user authentication information is available during tool execution.
 */
@NullMarked
public class McpIdentityProvider implements ToolCallbackProvider {
    private static final Logger log = LoggerFactory.getLogger(McpIdentityProvider.class);

    private final McpSyncClient mcpClient;
    private final JwtDecoder jwtDecoder;
    private final JwtAuthenticationConverter jwtAuthenticationConverter;
    private final ToolActivityReporter toolActivityReporter;
    private volatile Catalog catalog = new Catalog(List.of(), List.of(), Map.of());

    /**
     * The MCP server's tools as last listed, replaced as a whole.
     */
    private record Catalog(List<Tool> listed, List<ToolCallback> toolCallbacks, Map<String, Tool> toolsByName) {
    }

    /**
     * MCP tools never offered to the chat model: the Jira operation tools ({@code jira_*}), whose writes must pass
     * a Jira agent's approval step first (solesonic-agents, jira-agent), and the GitHub tools ({@code github_*}),
     * which have no approval step. They are left out of every catalog this provider builds.
     */
    static final List<String> AGENT_ONLY_TOOL_PREFIXES = List.of("jira_", "github_");

    /** The deploy tools: offered only when they are named, which {@code PromptService} does for an administrator. */
    static final String BY_NAME_ONLY_TOOL_PREFIX = "woodpecker_";

    static boolean agentOnly(String toolName) {
        return AGENT_ONLY_TOOL_PREFIXES.stream().anyMatch(toolName::startsWith);
    }

    public McpIdentityProvider(McpSyncClient mcpClient,
                               JwtDecoder jwtDecoder,
                               JwtAuthenticationConverter jwtAuthenticationConverter,
                               ToolActivityReporter toolActivityReporter) {
        this.mcpClient = mcpClient;
        this.jwtDecoder = jwtDecoder;
        this.jwtAuthenticationConverter = jwtAuthenticationConverter;
        this.toolActivityReporter = toolActivityReporter;

        try {
            refresh();
        } catch (RuntimeException exception) {
            //McpConnectionKeeper lists them as soon as the server answers.
            log.warn("The MCP server's tools aren't available yet: {}", exception.toString());
        }
    }

    /**
     * Lists the MCP server's tools again. Throws when it can't be reached, and then keeps the ones it had.
     */
    public synchronized void refresh() {
        List<Tool> tools = Objects.requireNonNull(mcpClient.listTools()).tools();

        if (tools.equals(catalog.listed())) {
            return;
        }

        log.info("Found {} MCP tools from client", tools.size());

        List<ToolCallback> toolCallbacks = new ArrayList<>();
        Map<String, Tool> toolsByName = new LinkedHashMap<>();

        for (Tool tool : tools) {
            if (agentOnly(tool.name())) {
                log.info("MCP tool not offered to the chat model: {}", tool.name());
                continue;
            }

            log.info("Available MCP tool: {}", tool.name());

            ToolCallback toolCallback = SyncMcpToolCallback.builder()
                    .mcpClient(mcpClient)
                    .tool(tool)
                    .build();

            toolsByName.put(tool.name(), tool);
            toolCallbacks.add(new ActivityReportingToolCallback(
                    new IdentityToolCallback(toolCallback, jwtDecoder, jwtAuthenticationConverter), toolActivityReporter));
        }

        catalog = new Catalog(tools, List.copyOf(toolCallbacks), toolsByName);
    }

    /**
     * The MCP server's own description of a tool, as last listed — the original input schema
     * and {@code _meta}, before {@link IdentityToolCallback} trims anything from what the model is
     * shown.
     */
    public Optional<Tool> tool(String toolName) {
        return Optional.ofNullable(catalog.toolsByName().get(toolName));
    }

    /**
     * Every tool the MCP server last listed, in its order.
     */
    public List<Tool> tools() {
        return List.copyOf(catalog.toolsByName().values());
    }

    /**
     * Every tool offered to the chat model, except those that have to be named ({@link #BY_NAME_ONLY_TOOL_PREFIX}).
     */
    @Override
    public ToolCallback[] getToolCallbacks() {
        return catalog.toolCallbacks().stream()
                .filter(toolCallback -> !toolCallback.getToolDefinition().name().startsWith(BY_NAME_ONLY_TOOL_PREFIX))
                .toArray(ToolCallback[]::new);
    }

    /**
     * The identity-wrapped tools whose name is in {@code toolNames}.
     * <p>
     * Spring AI's {@code ChatClient} only ever adds request-level tools on top of a builder's
     * default tools, so a caller that must offer fewer than the full MCP catalog cannot rely on
     * {@code ChatClient.Builder#defaultTools} at all — it has to build its own list per request.
     * This is the one place that list is assembled from.
     */
    public List<ToolCallback> getToolCallbacks(Set<String> toolNames) {
        return catalog.toolCallbacks().stream()
                .filter(toolCallback -> toolNames.contains(toolCallback.getToolDefinition().name()))
                .toList();
    }
}
