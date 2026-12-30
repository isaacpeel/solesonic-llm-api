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
    private final List<ToolCallback> toolCallbacks;
    private final JwtDecoder jwtDecoder;
    private final JwtAuthenticationConverter jwtAuthenticationConverter;
    private final ToolActivityReporter toolActivityReporter;
    private final Map<String, Tool> toolsByName;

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
        this.toolCallbacks = new ArrayList<>();
        this.toolsByName = new LinkedHashMap<>();
        initializeToolCallbacks();
    }

    private void initializeToolCallbacks() {
        try {
            Map<Tool, ToolCallback> rawCallbacks = allMcpToolCallbacks();

            log.debug("Initializing {} MCP tools with security context propagation", rawCallbacks.size());

            for (Map.Entry<Tool, ToolCallback> rawCallback : rawCallbacks.entrySet()) {
                toolCallbacks.add(new ActivityReportingToolCallback(
                        new IdentityToolCallback(rawCallback.getValue(), jwtDecoder, jwtAuthenticationConverter),
                        toolActivityReporter));
                log.debug("Wrapped MCP tool: {}", rawCallback.getKey().name());
            }
        } catch (Exception exception) {
            log.error("Failed to initialize MCP tools", exception);
        }
    }

    private Map<Tool, ToolCallback> allMcpToolCallbacks() {
        McpSchema.ListToolsResult listToolsResult = mcpClient.listTools();
        List<Tool> tools = Objects.requireNonNull(listToolsResult).tools();

        log.info("Found {} MCP tools from client", tools.size());

        Map<Tool, ToolCallback> callbacks = new LinkedHashMap<>();

        for (Tool tool : tools) {
            if (agentOnly(tool.name())) {
                log.info("MCP tool not offered to the chat model: {}", tool.name());
                continue;
            }

            log.info("Available MCP tool: {}", tool.name());
            toolsByName.put(tool.name(), tool);
            callbacks.put(tool, SyncMcpToolCallback.builder()
                    .mcpClient(mcpClient)
                    .tool(tool)
                    .build());
        }

        return callbacks;
    }

    /**
     * The MCP server's own description of a tool, as listed at startup — the original input schema
     * and {@code _meta}, before {@link IdentityToolCallback} trims anything from what the model is
     * shown.
     */
    public Optional<Tool> tool(String toolName) {
        return Optional.ofNullable(toolsByName.get(toolName));
    }

    /**
     * Every tool the MCP server listed at startup, in its order.
     */
    public List<Tool> tools() {
        return List.copyOf(toolsByName.values());
    }

    /**
     * Every tool offered to the chat model, except those that have to be named ({@link #BY_NAME_ONLY_TOOL_PREFIX}).
     */
    @Override
    public ToolCallback[] getToolCallbacks() {
        return toolCallbacks.stream()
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
        return toolCallbacks.stream()
                .filter(toolCallback -> toolNames.contains(toolCallback.getToolDefinition().name()))
                .toList();
    }
}
