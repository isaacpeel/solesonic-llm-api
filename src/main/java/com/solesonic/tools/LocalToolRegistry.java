package com.solesonic.tools;

import com.solesonic.model.prompt.LocalToolSlashCommand;
import com.solesonic.model.prompt.SlashCommand;
import com.solesonic.service.chat.events.ToolActivityReporter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The in-process tools, each wrapped in a {@link LocalToolCallback} so it runs as the user whose turn
 * it is and sees the whole tool context.
 */
@Component
public class LocalToolRegistry {
    private static final Logger log = LoggerFactory.getLogger(LocalToolRegistry.class);

    /**
     * Tools only the model calls, never offered as slash commands: {@code ask_experts} has {@code /experts}, the
     * orchestrator's own agent command, for the user, {@code ask_user} is the model's own question, and scheduling, the calendar and tasks are asked for in words.
     */
    static final java.util.Set<String> MODEL_ONLY_TOOLS = java.util.stream.Stream.of(
                    java.util.Set.of(ExpertsTool.ASK_EXPERTS, AskUserTool.ASK_USER, ScheduledActionTools.SCHEDULE_ACTION, ScheduledActionTools.LIST_SCHEDULED_ACTIONS,
                            ScheduledActionTools.DELETE_SCHEDULED_ACTION),
                    GoogleCalendarTools.NAMES, GoogleTasksTools.NAMES)
            .flatMap(java.util.Set::stream).collect(java.util.stream.Collectors.toUnmodifiableSet());

    private final Map<String, ToolCallback> toolCallbacksByName = new LinkedHashMap<>();

    public LocalToolRegistry(List<LocalTool> localTools,
                             JwtDecoder jwtDecoder,
                             JwtAuthenticationConverter jwtAuthenticationConverter,
                             ToolActivityReporter toolActivityReporter) {
        for (LocalTool localTool : localTools) {
            for (ToolCallback toolCallback : ToolCallbacks.from(localTool)) {
                String toolName = toolCallback.getToolDefinition().name();
                toolCallbacksByName.put(toolName, new ActivityReportingToolCallback(
                        new LocalToolCallback(toolCallback, jwtDecoder, jwtAuthenticationConverter), toolActivityReporter));

                log.debug("Registered local tool: {}", toolName);
            }
        }

        log.info("Local tool registry initialized with {} tool(s)", toolCallbacksByName.size());
    }

    public ToolCallback callback(String toolName) {
        return toolCallbacksByName.get(toolName);
    }

    public boolean contains(String toolName) {
        return toolCallbacksByName.containsKey(toolName);
    }

    /**
     * Every local tool as a slash command, except the ones only the model calls ({@link #MODEL_ONLY_TOOLS}).
     */
    public List<SlashCommand> asSlashCommands() {
        return toolCallbacksByName.values()
                .stream()
                .map(ToolCallback::getToolDefinition)
                .filter(toolDefinition -> !MODEL_ONLY_TOOLS.contains(toolDefinition.name()))
                .<SlashCommand>map(toolDefinition -> new LocalToolSlashCommand(
                        toolDefinition.name(),
                        toolDefinition.name(),
                        toolDefinition.description()))
                .toList();
    }
}
