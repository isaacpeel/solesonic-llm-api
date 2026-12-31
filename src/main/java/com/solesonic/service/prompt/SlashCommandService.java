package com.solesonic.service.prompt;

import com.solesonic.config.a2a.A2AAgentRegistry;
import com.solesonic.exception.ChatException;
import com.solesonic.mcp.client.IdentityToolCallback;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.prompt.ModelSlashCommand;
import com.solesonic.model.prompt.PromptSlashCommand;
import com.solesonic.model.prompt.SlashCommand;
import com.solesonic.model.prompt.ToolSlashCommand;
import com.solesonic.service.routing.ExpertRoute;
import com.solesonic.service.chat.events.ToolActivityReporter;
import com.solesonic.tools.ActivityReportingToolCallback;
import com.solesonic.tools.LocalToolRegistry;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.ai.tool.ToolCallback;
import org.apache.commons.collections4.ListUtils;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.exc.InvalidTypeIdException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.*;

import static com.solesonic.config.openai.ToolCallOpenAiConfig.TOOL_CALL_CHAT_MODEL;

@Service
public class SlashCommandService {
    private static final Logger log = LoggerFactory.getLogger(SlashCommandService.class);
    private static final String CACHE_KEY = "slash:commands:catalog";

    private static final TypeReference<List<SlashCommand>> CATALOG_TYPE_REFERENCE = new TypeReference<>() {
    };

    /**
     * Tools that are never slash commands: the GitHub ones, because the model would fill in a write's arguments with no
     * approval step, and the deploy tools, which only administrators have.
     */
    private static final List<String> HIDDEN_TOOL_PREFIXES = List.of("github_", "woodpecker_");

    /**
     * The log agent, which the client's "Analyze" button on an error message runs. It resolves without being offered; the
     * client leaves it out of its list.
     */
    static final String ANALYZE_COMMAND = "logs";

    private static final List<SlashCommand> BUILT_IN_COMMANDS = List.of(new ModelSlashCommand());

    private final McpSyncClient mcpSyncClient;
    private final ReactiveStringRedisTemplate redisTemplate;
    private final JsonMapper jsonMapper;
    private final ChatMemory chatMemory;
    private final long cacheTtlSeconds;
    private final boolean warmupOnStartup;
    private final Optional<A2AAgentRegistry> a2aAgentRegistry;
    private final LocalToolRegistry localToolRegistry;

    private final SimpleLoggerAdvisor simpleLoggerAdvisor = new SimpleLoggerAdvisor();
    private final OpenAiChatModel taskChatModel;
    private final JwtDecoder jwtDecoder;
    private final JwtAuthenticationConverter jwtAuthenticationConverter;
    private final ToolActivityReporter toolActivityReporter;
    private final Set<String> notOffered;
    private final Set<String> offeredNames;

    public SlashCommandService(List<McpSyncClient> mcpSyncClients,
                               ReactiveStringRedisTemplate redisTemplate,
                               JsonMapper jsonMapper,
                               ChatMemory chatMemory,
                               @Qualifier(TOOL_CALL_CHAT_MODEL) OpenAiChatModel taskChatModel,
                               Optional<A2AAgentRegistry> a2aAgentRegistry,
                               LocalToolRegistry localToolRegistry,
                               JwtDecoder jwtDecoder,
                               JwtAuthenticationConverter jwtAuthenticationConverter,
                               ToolActivityReporter toolActivityReporter,
                               List<ExpertRoute> expertRoutes,
                               @Value("${solesonic.llm.slash-commands.names}") Set<String> offeredNames,
                               @Value("${solesonic.llm.slash-commands.cache.ttl-seconds:3600}") long cacheTtlSeconds,
                               @Value("${solesonic.llm.slash-commands.cache.warmup-on-startup:true}") boolean warmupOnStartup) {
        this.redisTemplate = redisTemplate;
        this.jsonMapper = jsonMapper;
        this.chatMemory = chatMemory;
        this.cacheTtlSeconds = cacheTtlSeconds;
        this.warmupOnStartup = warmupOnStartup;
        this.a2aAgentRegistry = a2aAgentRegistry;
        this.localToolRegistry = localToolRegistry;
        this.jwtDecoder = jwtDecoder;
        this.jwtAuthenticationConverter = jwtAuthenticationConverter;
        this.toolActivityReporter = toolActivityReporter;
        this.notOffered = expertRoutes.stream()
                .filter(expertRoute -> !expertRoute.offeredAsCommand())
                .map(ExpertRoute::agentName)
                .collect(Collectors.toUnmodifiableSet());
        this.offeredNames = Set.copyOf(offeredNames);
        this.taskChatModel = taskChatModel;

        mcpSyncClient = mcpSyncClients.getFirst();
    }

    /**
     * A task client for an MCP tool, which is wrapped so it travels on the user's identity and nothing
     * internal reaches the MCP server.
     *
     * @param llmApiKey the user's own key, which every call through the client carries
     */
    public ChatClient taskClient(ToolCallback mcpToolCallback, LlmApiKey llmApiKey) {
        return localTaskClient(new ActivityReportingToolCallback(
                new IdentityToolCallback(mcpToolCallback, jwtDecoder, jwtAuthenticationConverter), toolActivityReporter), llmApiKey);
    }

    /**
     * A task client for a tool already wrapped for the turn, as every {@link LocalToolRegistry} callback is.
     */
    public ChatClient localTaskClient(ToolCallback toolCallback, LlmApiKey llmApiKey) {
        log.info("Creating task client with tool: {}", toolCallback.getToolDefinition().name());

        return ChatClient.builder(taskChatModel)
                .defaultOptions(OpenAiChatOptions.builder().customHeaders(llmApiKey.authorizationHeaders()))
                .defaultTools(toolCallback)
                .defaultAdvisors(
                        MessageChatMemoryAdvisor.builder(chatMemory).build(),
                        simpleLoggerAdvisor
                )
                .build();
    }

    /**
     * Resolves commands for routing, which is why setting commands never match — including an MCP
     * prompt or tool that shares a setting command's name.
     */
    public List<SlashCommand> commands(Set<String> commands) {

        var matched = slashCommands().stream()
                .filter(slashCommand -> !SlashCommand.SETTING_COMMANDS.contains(slashCommand.command()))
                .filter(slashCommand -> commands.contains(slashCommand.command()))
                .toList();

        if (matched.isEmpty()) {
            throw new ChatException("No commands found for commands: " + commands);
        }

        return matched;
    }

    public List<SlashCommand> typeAhead(String searchInput) {
        log.info("Type ahead for commands search: {}", searchInput);

        List<SlashCommand> allCommands = slashCommands();

        if (StringUtils.isEmpty(searchInput)) {
            return allCommands;
        }

        String searchTerm = searchInput.toLowerCase();

        List<SlashCommand> matches = allCommands.stream()
                .filter(slashCommand -> {
                    String command = slashCommand.command().toLowerCase();
                    String description = StringUtils.defaultString(slashCommand.description()).toLowerCase();
                    return command.contains(searchTerm) || description.contains(searchTerm);
                })
                .toList();

        if (matches.isEmpty()) {
            return allCommands;
        }

        return matches;
    }

    /**
     * The built-in commands, then the MCP-sourced catalog, then the A2A agents and local tools.
     * <p>
     * Built-ins come first so that an MCP prompt or tool of the same name cannot shadow one —
     * {@code PromptService} takes the first match — and they are added on every read rather than
     * cached, so a catalog written to Redis before a built-in existed cannot hide it.
     * <p>
     * Only the MCP prompts and tools are cached. The agents and local tools are already held in memory,
     * and the agents are read live so that one added to or removed from LiteLLM is offered or withdrawn
     * as soon as the registry refreshes, not when the cached catalog expires. An expert may be left
     * out, because only the router chooses it ({@link ExpertRoute#offeredAsCommand}).
     * <p>
     * Of all these only the ones named in {@code solesonic.llm.slash-commands.names} exist, to be listed or run.
     */
    public List<SlashCommand> slashCommands() {
        List<SlashCommand> agentCommands = a2aAgentRegistry
                .map(A2AAgentRegistry::asSlashCommands)
                .orElse(List.of())
                .stream()
                .filter(slashCommand -> !notOffered.contains(slashCommand.command()))
                .toList();

        return ListUtils.union(
                        ListUtils.union(ListUtils.union(BUILT_IN_COMMANDS, catalogCommands()), agentCommands),
                        localToolRegistry.asSlashCommands())
                .stream()
                .filter(slashCommand -> offeredNames.contains(slashCommand.command()) || ANALYZE_COMMAND.equals(slashCommand.command()))
                .toList();
    }

    /**
     * Whether a user can choose any slash command at all.
     */
    public boolean offersCommands() {
        return !offeredNames.isEmpty();
    }

    private List<SlashCommand> catalogCommands() {
        String cachedPayload = redisTemplate.opsForValue()
                .get(CACHE_KEY)
                .block();

        if (StringUtils.isNotBlank(cachedPayload)) {
            try {
                return jsonMapper.readValue(cachedPayload, CATALOG_TYPE_REFERENCE);
            } catch (InvalidTypeIdException invalidTypeIdException) {
                log.warn("Cached slash-commands schema is stale, refreshing: {}", invalidTypeIdException.getMessage());
            }
        }

        return refreshSlashCommands();
    }

    public List<SlashCommand> refreshSlashCommands() {
        List<SlashCommand> slashCommands = loadSlashCommandsFromMcp();

        if (slashCommands.isEmpty()) {
            return slashCommands;
        }

        slashCommands
                .forEach(slashCommand -> log.debug("Loaded command: {}", slashCommand.name()));

        String serializedPayload = jsonMapper.writerFor(CATALOG_TYPE_REFERENCE).writeValueAsString(slashCommands);

        redisTemplate.opsForValue()
                .set(CACHE_KEY, serializedPayload, Duration.ofSeconds(cacheTtlSeconds))
                .onErrorResume(exception -> {
                    log.warn("Failed to cache slash-commands catalog in Redis: {}", exception.getMessage());

                    return Mono.just(Boolean.FALSE);
                })
                .block();

        return slashCommands;
    }

    @EventListener(ApplicationReadyEvent.class)
    @org.springframework.core.annotation.Order(org.springframework.core.Ordered.HIGHEST_PRECEDENCE)
    public void warmupCatalogOnStartup() {
        if (!warmupOnStartup) {
            return;
        }

        redisTemplate.delete(CACHE_KEY)
                .doOnSuccess(_ -> log.info("Purged slash-commands cache on startup"))
                .onErrorResume(exception -> {
                    log.warn("Failed to purge slash-commands cache on startup: {}", exception.getMessage());
                    return Mono.just(0L);
                })
                .block();

        try {
            List<SlashCommand> slashCommands = slashCommands();
            log.info("Slash-commands prompt catalog ready with {} commands(s)", slashCommands.size());
        } catch (RuntimeException exception) {
            //Loaded by the first request that finds the MCP server answering.
            log.warn("The slash-commands catalog isn't available yet: {}", exception.toString());
        }
    }

    private List<SlashCommand> loadSlashCommandsFromMcp() {
        McpSchema.ListPromptsResult listPromptsResult = mcpSyncClient.listPrompts();

        List<SlashCommand> promptCommands = List.of();

        if (listPromptsResult != null) {
            List<McpSchema.Prompt> mcpPrompts = listPromptsResult.prompts();

            promptCommands = mcpPrompts.stream()
                    .filter(listedPrompt -> StringUtils.isNotBlank(listedPrompt.name()))
                    .filter(listPrompt -> listPrompt.meta() != null)
                    .filter(listedPrompt -> listedPrompt.meta().get(SlashCommand.COMMAND) != null)
                    .<SlashCommand>map(PromptSlashCommand::new)
                    .sorted(Comparator.comparing(SlashCommand::command))
                    .toList();
        }

        List<SlashCommand> toolCommands = List.of();

        try {
            McpSchema.ListToolsResult listToolsResult = mcpSyncClient.listTools();

            //A local tool of the same name wins: routing takes the first match, and MCP tools come first.
            toolCommands = listToolsResult.tools().stream()
                    .filter(tool -> StringUtils.isNotBlank(tool.name()))
                    .filter(tool -> HIDDEN_TOOL_PREFIXES.stream().noneMatch(tool.name()::startsWith))
                    .filter(tool -> !localToolRegistry.contains(tool.name()))
                    .<SlashCommand>map(ToolSlashCommand::new)
                    .sorted(Comparator.comparing(SlashCommand::command))
                    .toList();
        } catch (IllegalStateException exception) {
            log.warn("MCP server does not support tools capability; skipping tool commands: {}",
                    exception.getMessage());
        }

        return ListUtils.union(promptCommands, toolCommands);
    }
}
