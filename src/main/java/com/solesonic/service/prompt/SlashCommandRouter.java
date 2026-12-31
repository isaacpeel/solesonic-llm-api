package com.solesonic.service.prompt;

import com.solesonic.mcp.client.McpIdentityProvider;
import com.solesonic.model.chat.ResponseMetadataCapture;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.prompt.AgentSlashCommand;
import com.solesonic.model.prompt.LocalToolSlashCommand;
import com.solesonic.model.prompt.ModelSlashCommand;
import com.solesonic.model.prompt.PromptSlashCommand;
import com.solesonic.model.prompt.SlashCommand;
import com.solesonic.model.prompt.ToolSlashCommand;
import com.solesonic.service.a2a.A2AAgentService;
import com.solesonic.service.chat.ChatMessageService;
import com.solesonic.service.litellm.LiteLlmHeaderRegistry;
import com.solesonic.service.prompt.AttachmentContextResolver.AttachmentResolution;
import com.solesonic.service.rag.VectorStoreService;
import com.solesonic.service.user.UserPreferencesService;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.solesonic.config.chat.ChatConfig.DEFAULT_CHAT_CLIENT;
import static com.solesonic.config.chat.ResponseMetadataCaptureAdvisor.RESPONSE_METADATA_CAPTURE;
import static com.solesonic.service.prompt.ChatStreamSupport.capturingContentFlux;
import static com.solesonic.service.prompt.ChatStreamSupport.chatOptions;
import static com.solesonic.service.prompt.PromptService.AGENT_NAME;
import static com.solesonic.service.prompt.PromptService.USER_MESSAGE;
import static org.springframework.ai.chat.client.advisor.api.MemoryAdvisor.CONVERSATION_ID;

/**
 * Runs a tool or prompt command. An agent command goes to its agent ({@code TurnRouter}), and {@code /model} is a setting
 * command applied through REST, so neither arrives here.
 */
@Service
public class SlashCommandRouter {
    private static final Logger log = LoggerFactory.getLogger(SlashCommandRouter.class);

    private final ChatClient chatClient;
    private final McpSyncClient mcpClient;
    private final McpIdentityProvider mcpIdentityProvider;
    private final ToolCallService toolCallService;
    private final VectorStoreService vectorStoreService;
    private final ChatMessageService chatMessageService;
    private final LiteLlmHeaderRegistry liteLlmHeaderRegistry;
    private final String agentName;
    private final Duration chatTimeout;

    public SlashCommandRouter(@Qualifier(DEFAULT_CHAT_CLIENT) ChatClient chatClient,
                              McpSyncClient mcpClient,
                              McpIdentityProvider mcpIdentityProvider,
                              ToolCallService toolCallService,
                              VectorStoreService vectorStoreService,
                              ChatMessageService chatMessageService,
                              LiteLlmHeaderRegistry liteLlmHeaderRegistry,
                              @Value("${solesonic.llm.bot.name}") String agentName,
                              @Value("${spring.ai.openai.chat.timeout}") Duration chatTimeout) {
        this.chatClient = chatClient;
        this.mcpClient = mcpClient;
        this.mcpIdentityProvider = mcpIdentityProvider;
        this.toolCallService = toolCallService;
        this.vectorStoreService = vectorStoreService;
        this.chatMessageService = chatMessageService;
        this.liteLlmHeaderRegistry = liteLlmHeaderRegistry;
        this.agentName = agentName;
        this.chatTimeout = chatTimeout;
    }

    /**
     * @param message     the user's own words. The tool routes are given nothing else — image prose
     *                    in a tool's arguments is a search for the wrong thing
     * @param attachments what this send's attachments amount to: a rendered block for the routes
     *                    with a message structure
     * @param contextMap  tool context forwarded to any MCP tool called mid-turn
     * @param model       the chat model this turn uses — the chat's selection or the default,
     *                    resolved once by {@code PromptService}
     * @param llmApiKey   the user's own key, which every model call of the turn carries
     */
    public Flux<String> route(SlashCommand slashCommand,
                              UUID chatId,
                              UUID userId,
                              String message,
                              AttachmentResolution attachments,
                              Map<String, Object> contextMap,
                              String model,
                              LlmApiKey llmApiKey) {

        return route(slashCommand, chatId, userId, message, attachments, contextMap, model, llmApiKey, null);
    }

    /**
     * {@link #route} for a command sent in a shared conversation, whose answer the whole room reads.
     * Whatever the command does, it does with the conversation's own scope:
     * <ul>
     *   <li>a tool command runs only if its tool is in {@code allowedTools};</li>
     *   <li>an MCP prompt retrieves from the conversation and the global corpus (not the sender's library)
     *       and may call only {@code allowedTools};</li>
     *   <li>an agent command is never run, because it would run as the sender.</li>
     * </ul>
     * Reaching a refusal here means a command got past {@code SharedCommandPolicy}, which is a bug.
     *
     * @param allowedTools the tools a shared conversation may call
     */
    public Flux<String> routeShared(SlashCommand slashCommand,
                                    UUID chatId,
                                    UUID userId,
                                    String message,
                                    AttachmentResolution attachments,
                                    Map<String, Object> contextMap,
                                    String model,
                                    LlmApiKey llmApiKey,
                                    Set<String> allowedTools) {

        return route(slashCommand, chatId, userId, message, attachments, contextMap, model, llmApiKey, Set.copyOf(allowedTools));
    }

    /**
     * @param sharedTools null for a private chat; for a shared conversation, the tools it may call
     */
    private Flux<String> route(SlashCommand slashCommand,
                               UUID chatId,
                               UUID userId,
                               String message,
                               AttachmentResolution attachments,
                               Map<String, Object> contextMap,
                               String model,
                               LlmApiKey llmApiKey,
                               Set<String> sharedTools) {

        String timeZoneRule = timeZoneRule(contextMap, sharedTools != null);

        return switch (slashCommand) {
            case PromptSlashCommand promptCommand -> streamMcpPrompt(promptCommand, chatId, userId, message, attachments, contextMap, model, llmApiKey, sharedTools, timeZoneRule);

            case ToolSlashCommand toolCommand -> {
                requireSharedTool(sharedTools, toolCommand.name());

                yield toolCallService.stream(chatId, message, toolCommand, contextMap, llmApiKey, timeZoneRule);
            }

            case LocalToolSlashCommand localToolCommand -> {
                requireSharedTool(sharedTools, localToolCommand.name());

                yield toolCallService.streamLocal(chatId, message, localToolCommand, contextMap, llmApiKey, timeZoneRule);
            }

            case AgentSlashCommand agentCommand -> throw new IllegalStateException(
                    "An agent command goes to the agent (TurnRouter), and never runs in a shared conversation: " + agentCommand.command());

            case ModelSlashCommand _ -> throw new IllegalStateException(
                    "/model is a setting command and is never routed as a chat turn");
        };
    }

    /**
     * Fetches the named prompt from the MCP server and streams a one-off call built from it.
     * <p>
     * The MCP round trip happens here, eagerly, rather than inside the returned {@code Flux} —
     * which is what {@code buildPrompt} needs, since the prompt has to exist before the call can be
     * described at all.
     */
    private Flux<String> streamMcpPrompt(PromptSlashCommand promptCommand,
                                         UUID chatId,
                                         UUID userId,
                                         String message,
                                         AttachmentResolution attachments,
                                         Map<String, Object> contextMap,
                                         String model,
                                         LlmApiKey llmApiKey,
                                         Set<String> sharedTools,
                                         String timeZoneRule) {

        log.info("Prompt invoke: {}", promptCommand.name());

        //Taken before the call, so the lookup that attaches the turn's accounting finds the row the
        //chat memory advisor is about to write rather than the previous turn's.
        ZonedDateTime since = ZonedDateTime.now();

        //Joins this turn to the x-litellm-* headers of the HTTP calls it is about to make; the two
        //reach the application on different threads and share nothing else.
        UUID correlationId = UUID.randomUUID();

        ResponseMetadataCapture responseMetadataCapture = new ResponseMetadataCapture();

        McpSchema.GetPromptRequest getPromptRequest = McpSchema.GetPromptRequest.builder(promptCommand.name())
                .arguments(Map.of(USER_MESSAGE, message, AGENT_NAME, agentName))
                .build();

        McpSchema.GetPromptResult getPromptResult = mcpClient.getPrompt(getPromptRequest);

        Prompt prompt = leadingWith(timeZoneRule, promptCommand.buildPrompt(getPromptResult, message, attachments.attachmentContext()));
        ToolCallback[] toolCallbacks = sharedTools == null
                ? mcpIdentityProvider.getToolCallbacks()
                : mcpIdentityProvider.getToolCallbacks(sharedTools).toArray(new ToolCallback[0]);

        Advisor retrievalAdvisor = sharedTools == null
                ? vectorStoreService.retrievalAugmentationAdvisor(userId, chatId, llmApiKey)
                : vectorStoreService.sharedRetrievalAugmentationAdvisor(chatId, llmApiKey);

        Flux<ChatResponse> promptChatResponse = chatClient.prompt(prompt)
                .tools((Object[]) toolCallbacks)
                .advisors(retrievalAdvisor)
                .advisors(advisorSpec -> advisorSpec
                        .param(CONVERSATION_ID, chatId)
                        .param(RESPONSE_METADATA_CAPTURE, responseMetadataCapture))
                .toolContext(contextMap)
                .options(chatOptions(model, chatTimeout, correlationId, llmApiKey))
                .stream()
                .chatResponse();

        return capturingContentFlux(promptChatResponse, responseMetadataCapture, chatMessageService,
                liteLlmHeaderRegistry, chatId, since, correlationId);
    }

    /**
     * The block for the zone {@code PromptService} put in the turn's tool context.
     */
    private static String timeZoneRule(Map<String, Object> contextMap, boolean shared) {
        ZoneId zone = contextMap.get(A2AAgentService.TIME_ZONE_METADATA_KEY) instanceof String name ? ZoneId.of(name)
                : UserPreferencesService.DEFAULT_TIME_ZONE;

        return shared ? UserTimeZoneRule.forSharedChat(zone, Instant.now()) : UserTimeZoneRule.forUser(zone, Instant.now());
    }

    private static Prompt leadingWith(String systemText, Prompt prompt) {
        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(systemText));
        messages.addAll(prompt.getInstructions());

        return new Prompt(messages);
    }

    private static void requireSharedTool(Set<String> sharedTools, String tool) {
        if (sharedTools != null && !sharedTools.contains(tool)) {
            throw new IllegalStateException("A shared conversation does not allow the tool " + tool);
        }
    }
}
