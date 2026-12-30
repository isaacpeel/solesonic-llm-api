package com.solesonic.mcp.client;

import com.solesonic.service.chat.events.ToolActivityReporter;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * No {@code github_*} tool may reach the chat model, in any turn. A {@code woodpecker_*} tool does only when it is named.
 */
class McpIdentityProviderTest {

    private McpIdentityProvider mcpIdentityProvider;

    @BeforeEach
    void setUp() {
        McpSyncClient mcpClient = mock(McpSyncClient.class);
        when(mcpClient.listTools()).thenReturn(new McpSchema.ListToolsResult(List.of(
                tool("github_merge_pull_request"), tool("jira_delete_issue"), tool("web_search"),
                tool("woodpecker_start_pipeline")), null, null));

        mcpIdentityProvider = new McpIdentityProvider(mcpClient, mock(JwtDecoder.class),
                mock(JwtAuthenticationConverter.class), mock(ToolActivityReporter.class));
    }

    private static Tool tool(String name) {
        return Tool.builder(name, Map.of("type", "object")).description(name).build();
    }

    @Test
    void theFullCatalogHoldsNoGithubTool() {
        assertThat(mcpIdentityProvider.getToolCallbacks())
                .extracting(toolCallback -> toolCallback.getToolDefinition().name())
                .containsExactly("web_search");
        assertThat(mcpIdentityProvider.tools()).extracting(Tool::name).doesNotContain("github_merge_pull_request");
    }

    @Test
    void aDeployToolIsLeftOutOfTheFullCatalogButReturnedWhenItIsNamed() {
        assertThat(mcpIdentityProvider.getToolCallbacks())
                .extracting(toolCallback -> toolCallback.getToolDefinition().name())
                .doesNotContain("woodpecker_start_pipeline");
        assertThat(mcpIdentityProvider.getToolCallbacks(Set.of("woodpecker_start_pipeline")))
                .extracting(toolCallback -> toolCallback.getToolDefinition().name())
                .containsExactly("woodpecker_start_pipeline");
    }

    @Test
    void aGithubToolIsNotOfferedEvenWhenItIsNamed() {
        assertThat(mcpIdentityProvider.getToolCallbacks(Set.of("github_merge_pull_request", "web_search")))
                .extracting(toolCallback -> toolCallback.getToolDefinition().name())
                .containsExactly("web_search");
    }
}
