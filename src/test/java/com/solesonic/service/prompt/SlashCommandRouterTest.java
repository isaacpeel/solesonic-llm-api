package com.solesonic.service.prompt;

import com.solesonic.mcp.client.McpIdentityProvider;
import com.solesonic.model.chat.attachment.ChatAttachmentSummary;
import com.solesonic.model.chat.ResponseMetadata;
import com.solesonic.model.chat.attachment.ChatAttachmentDescription;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.prompt.AgentSlashCommand;
import com.solesonic.model.prompt.LocalToolSlashCommand;
import com.solesonic.model.prompt.ModelSlashCommand;
import com.solesonic.model.prompt.PromptSlashCommand;
import com.solesonic.model.prompt.SlashCommand;
import com.solesonic.model.prompt.ToolSlashCommand;
import com.solesonic.service.a2a.A2AAgentService;
import com.solesonic.service.a2a.A2AStickyAgentService;
import com.solesonic.service.chat.ChatMessageService;
import com.solesonic.service.litellm.LiteLlmHeaderRegistry;
import com.solesonic.service.prompt.AttachmentContextResolver.AttachmentResolution;
import com.solesonic.service.rag.VectorStoreService;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import com.solesonic.service.user.UserPreferencesService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Clock;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SlashCommandRouterTest {

    private static final String SERVER_REPORTED_MODEL = "qwen3-8b-instruct-q6";

    @Mock
    private ChatClient chatClient;
    @Mock
    private McpSyncClient mcpClient;
    @Mock
    private McpIdentityProvider mcpIdentityProvider;
    @Mock
    private ToolCallService toolCallService;
    @Mock
    private A2AAgentService a2aAgentService;
    @Mock
    private A2AStickyAgentService a2aStickyAgentService;
    @Mock
    private VectorStoreService vectorStoreService;
    @Mock
    private ChatMessageService chatMessageService;
    @Mock
    private JiraRoute jiraRoute;
    @Mock
    private ChatClient.ChatClientRequestSpec requestSpec;
    @Mock
    private ChatClient.StreamResponseSpec streamResponseSpec;

    private UUID chatId;
    private UUID userId;

    private SlashCommandRouter slashCommandRouter;

    private static final AttachmentResolution NO_ATTACHMENTS =
            new AttachmentResolution(List.of(), null);

    private static final Map<String, Object> CONTEXT_MAP = Map.of("userToken", "token-abc");
    private static final String DEFAULT_RULE = UserTimeZoneRule.forUser(UserPreferencesService.DEFAULT_TIME_ZONE, java.time.Instant.now());

    private static final LlmApiKey LLM_API_KEY = new LlmApiKey("sk-user-0000000001");

    @BeforeEach
    void setUp() {
        chatId = UUID.randomUUID();
        userId = UUID.randomUUID();

        slashCommandRouter = new SlashCommandRouter(
                chatClient,
                mcpClient,
                mcpIdentityProvider,
                toolCallService,
                a2aAgentService,
                a2aStickyAgentService,
                vectorStoreService,
                chatMessageService,
                new LiteLlmHeaderRegistry(Clock.systemUTC()),
                jiraRoute,
                "Izzy",
                Duration.ofMinutes(30));

        lenient().when(vectorStoreService.retrievalAugmentationAdvisor(any(UUID.class), any(UUID.class), any(LlmApiKey.class)))
                .thenReturn(mock(Advisor.class));
    }

    /**
     * {@code /model} is a setting command: the streaming endpoints refuse it and routing never resolves
     * it, so reaching this arm is a bug, and it must not release a sticky agent on its way out.
     */
    @Test
    void route_model_isNeverRouted() {
        assertThatThrownBy(() -> route(new ModelSlashCommand(), "openai/gpt-4o", NO_ATTACHMENTS).blockLast())
                .isInstanceOf(IllegalStateException.class);

        verifyNoInteractions(a2aStickyAgentService, chatClient, mcpClient, toolCallService, a2aAgentService);
    }

    @Test
    void route_promptSlashCommand_streamsWithTheModelItIsGiven() {
        PromptSlashCommand promptCommand = new PromptSlashCommand("/ask", "ask", "Ask a question");

        McpSchema.TextContent userContent = new McpSchema.TextContent(null, "tell me something", null);
        McpSchema.PromptMessage userMessage = new McpSchema.PromptMessage(McpSchema.Role.USER, userContent);
        McpSchema.GetPromptResult getPromptResult =
                new McpSchema.GetPromptResult(null, List.of(userMessage), null);

        when(mcpClient.getPrompt(any(McpSchema.GetPromptRequest.class))).thenReturn(getPromptResult);
        when(a2aStickyAgentService.deactivate(chatId)).thenReturn(Mono.empty());
        stubPromptChain(Flux.just("answer"));

        StepVerifier.create(slashCommandRouter.route(promptCommand, chatId, userId, "tell me something",
                        NO_ATTACHMENTS, CONTEXT_MAP, "openai/gpt-4o", LLM_API_KEY))
                .expectNext("answer")
                .verifyComplete();

        ArgumentCaptor<OpenAiChatOptions.Builder> optionsCaptor = ArgumentCaptor.captor();
        verify(requestSpec).options(optionsCaptor.capture());

        OpenAiChatOptions options = optionsCaptor.getValue().build();

        assertThat(options.getModel()).isEqualTo("openai/gpt-4o");
        assertThat(options.getCustomHeaders()).containsEntry("Authorization", "Bearer sk-user-0000000001");
        verify(vectorStoreService).retrievalAugmentationAdvisor(userId, chatId, LLM_API_KEY);
    }

    private void stubPromptChain(Flux<String> emissions) {
        stubPromptResponses(
                emissions.map(text -> new ChatResponse(List.of(new Generation(new AssistantMessage(text))))));
    }

    private void stubPromptResponses(Flux<ChatResponse> chatResponses) {
        when(chatClient.prompt(any(Prompt.class))).thenReturn(requestSpec);
        //A single-element array keeps this a one-argument varargs call on both sides of the stub,
        //since ToolCallback[] is spread directly into Object... rather than wrapped as one element.
        when(mcpIdentityProvider.getToolCallbacks()).thenReturn(new ToolCallback[] { mock(ToolCallback.class) });
        when(requestSpec.tools(any())).thenReturn(requestSpec);
        lenient().when(requestSpec.advisors(ArgumentMatchers.<Consumer<ChatClient.AdvisorSpec>>any()))
                .thenReturn(requestSpec);
        lenient().when(requestSpec.advisors(ArgumentMatchers.<Advisor>any())).thenReturn(requestSpec);
        when(requestSpec.toolContext(any())).thenReturn(requestSpec);
        when(requestSpec.options(any())).thenReturn(requestSpec);
        when(requestSpec.stream()).thenReturn(streamResponseSpec);
        when(streamResponseSpec.chatResponse()).thenReturn(chatResponses);
    }

    /**
     * A turn the server reported on. The model name is deliberately not the one the call requested —
     * this field records what actually answered.
     */
    @SuppressWarnings("all")
    private static Flux<ChatResponse> reportedTurn(String text) {
        return Flux.just(new ChatResponse(
                List.of(new Generation(new AssistantMessage(text),
                        ChatGenerationMetadata.builder().finishReason("STOP").build())),
                ChatResponseMetadata.builder()
                        .model(SERVER_REPORTED_MODEL)
                        .id("chatcmpl-1")
                        .usage(new DefaultUsage(300, 40, 340))
                        .build()));
    }

    private static ToolSlashCommand toolSlashCommand() {
        McpSchema.Tool mcpTool = mock(McpSchema.Tool.class);
        when(mcpTool.name()).thenReturn("search");
        when(mcpTool.description()).thenReturn("Search tool");

        return new ToolSlashCommand(mcpTool);
    }

    private static AttachmentResolution withImage(String fileName, String visionDescription) {
        ChatAttachmentDescription attachmentDescription =
                new ChatAttachmentDescription(UUID.randomUUID(), fileName, null, visionDescription);

        return new AttachmentResolution(List.of(attachmentDescription),
                "The user attached 1 image(s). " + fileName + ": " + visionDescription);
    }

    @Test
    void route_promptSlashCommand_fetchesTheMcpPromptAndStreams() {
        PromptSlashCommand promptCommand = new PromptSlashCommand("/ask", "ask", "Ask a question");

        McpSchema.TextContent userContent = new McpSchema.TextContent(null, "tell me something", null);
        McpSchema.PromptMessage userMessage = new McpSchema.PromptMessage(McpSchema.Role.USER, userContent);
        McpSchema.GetPromptResult getPromptResult =
                new McpSchema.GetPromptResult(null, List.of(userMessage), null);

        when(mcpClient.getPrompt(any(McpSchema.GetPromptRequest.class))).thenReturn(getPromptResult);
        when(a2aStickyAgentService.deactivate(chatId)).thenReturn(Mono.empty());
        stubPromptChain(Flux.just("answer"));

        StepVerifier.create(route(promptCommand, "tell me something", NO_ATTACHMENTS))
                .expectNext("answer")
                .verifyComplete();

        verify(a2aStickyAgentService).deactivate(chatId);
    }

    /**
     * The MCP-prompt route reaches a chat model like any other, so its turn is costed and attributed
     * like any other.
     */
    @Test
    void route_promptSlashCommand_persistsWhatTheServerReportedForTheTurn() {
        PromptSlashCommand promptCommand = new PromptSlashCommand("/ask", "ask", "Ask a question");

        McpSchema.TextContent userContent = new McpSchema.TextContent(null, "tell me something", null);
        McpSchema.PromptMessage userMessage = new McpSchema.PromptMessage(McpSchema.Role.USER, userContent);
        McpSchema.GetPromptResult getPromptResult =
                new McpSchema.GetPromptResult(null, List.of(userMessage), null);

        when(mcpClient.getPrompt(any(McpSchema.GetPromptRequest.class))).thenReturn(getPromptResult);
        when(a2aStickyAgentService.deactivate(chatId)).thenReturn(Mono.empty());
        AdvisorCaptureFeed advisorCaptureFeed = new AdvisorCaptureFeed();
        stubPromptResponses(advisorCaptureFeed.feeding(reportedTurn("answer")));
        advisorCaptureFeed.readAdvisorParamsOf(requestSpec);

        StepVerifier.create(route(promptCommand, "tell me something", NO_ATTACHMENTS))
                .expectNext("answer")
                .verifyComplete();

        ArgumentCaptor<ResponseMetadata> metadataCaptor = ArgumentCaptor.captor();

        verify(chatMessageService).updateResponseMetadata(eq(chatId), any(ZonedDateTime.class),
                metadataCaptor.capture(), anyList());

        assertThat(metadataCaptor.getValue().model()).isEqualTo(SERVER_REPORTED_MODEL);
        assertThat(metadataCaptor.getValue().totalTokens()).isEqualTo(340);
    }

    /**
     * The A2A route never reaches a chat model, so it has nothing to record — and the tool routes
     * record their own turn inside {@link ToolCallService}, which uses a different model entirely.
     */
    @Test
    void route_agentSlashCommand_recordsNoResponseMetadata() {
        AgentSlashCommand agentCommand = new AgentSlashCommand("weather-agent", "weather-agent", "Weather");

        when(a2aStickyAgentService.activate(chatId, "weather-agent")).thenReturn(Mono.empty());
        when(a2aAgentService.delegate(eq(chatId), eq("weather-agent"), anyString(), any(), any(), any()))
                .thenReturn(Flux.just("a2a-result"));

        StepVerifier.create(route(agentCommand, "what is the weather?", NO_ATTACHMENTS))
                .expectNext("a2a-result")
                .verifyComplete();

        verifyNoInteractions(chatMessageService);
    }

    /**
     * The attachment block reaches this route as its own message inside the built prompt, never
     * folded into the user's words: the retrieval advisor rewrites only the last user message, and
     * anything inside that rewrite competes with the passages it is meant to introduce.
     */
    @Test
    void route_promptSlashCommand_carriesTheAttachmentBlockAsItsOwnMessage() {
        PromptSlashCommand promptCommand = new PromptSlashCommand("/ask", "ask", "Ask a question");

        McpSchema.TextContent userContent = new McpSchema.TextContent(null, "what is this?", null);
        McpSchema.PromptMessage userMessage = new McpSchema.PromptMessage(McpSchema.Role.USER, userContent);
        McpSchema.GetPromptResult getPromptResult =
                new McpSchema.GetPromptResult(null, List.of(userMessage), null);

        when(mcpClient.getPrompt(any(McpSchema.GetPromptRequest.class))).thenReturn(getPromptResult);
        when(a2aStickyAgentService.deactivate(chatId)).thenReturn(Mono.empty());
        stubPromptChain(Flux.just("a login screen"));

        StepVerifier.create(route(promptCommand, "what is this?", withImage("screenshot.png", "a login screen")))
                .expectNext("a login screen")
                .verifyComplete();

        ArgumentCaptor<Prompt> promptCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatClient).prompt(promptCaptor.capture());

        assertThat(promptCaptor.getValue().getInstructions())
                .anySatisfy(message -> assertThat(message.getText()).contains("screenshot.png"));

        //The user's own words survive as a message of their own.
        assertThat(promptCaptor.getValue().getInstructions())
                .anySatisfy(message -> assertThat(message.getText()).isEqualTo("what is this?"));
    }

    @Test
    void route_toolSlashCommand_releasesTheStickyAgentAndDelegates() {
        ToolSlashCommand toolCommand = toolSlashCommand();

        when(a2aStickyAgentService.deactivate(chatId)).thenReturn(Mono.empty());
        when(toolCallService.stream(eq(chatId), anyString(), eq(toolCommand), any(), eq(LLM_API_KEY), anyString()))
                .thenReturn(Flux.just("tool-result"));

        StepVerifier.create(route(toolCommand, "search for cats", NO_ATTACHMENTS))
                .expectNext("tool-result")
                .verifyComplete();

        verify(a2aStickyAgentService).deactivate(chatId);
        verify(toolCallService).stream(chatId, "search for cats", toolCommand, CONTEXT_MAP, LLM_API_KEY, DEFAULT_RULE);
    }

    @Test
    void route_localToolSlashCommand_releasesTheStickyAgentAndDelegatesLocally() {
        LocalToolSlashCommand localToolCommand =
                new LocalToolSlashCommand("create_invoice", "create_invoice", "Create an invoice");

        when(a2aStickyAgentService.deactivate(chatId)).thenReturn(Mono.empty());
        when(toolCallService.streamLocal(eq(chatId), anyString(), eq(localToolCommand), any(), eq(LLM_API_KEY), anyString()))
                .thenReturn(Flux.just("local-tool-result"));

        StepVerifier.create(route(localToolCommand, "invoice Acme for 200", NO_ATTACHMENTS))
                .expectNext("local-tool-result")
                .verifyComplete();

        verify(a2aStickyAgentService).deactivate(chatId);
        verify(toolCallService).streamLocal(chatId, "invoice Acme for 200", localToolCommand, CONTEXT_MAP, LLM_API_KEY, DEFAULT_RULE);
        verifyNoInteractions(mcpClient);
    }

    @Test
    void route_agentSlashCommand_activatesTheStickyAgentAndDelegates() {
        AgentSlashCommand agentCommand = new AgentSlashCommand("weather-agent", "weather-agent", "Weather");

        when(a2aStickyAgentService.activate(chatId, "weather-agent")).thenReturn(Mono.empty());
        when(a2aAgentService.delegate(eq(chatId), eq("weather-agent"), anyString(), any(), any(), any()))
                .thenReturn(Flux.just("a2a-result"));

        StepVerifier.create(route(agentCommand, "what is the weather?", NO_ATTACHMENTS))
                .expectNext("a2a-result")
                .verifyComplete();

        verify(a2aStickyAgentService).activate(chatId, "weather-agent");
        verify(a2aAgentService).delegate(eq(chatId), eq("weather-agent"), eq("what is the weather?"), any(), eq(Map.of()), any());
    }

    @Test
    void route_theJiraCommand_sendsTheChatsLatestFiles() {
        UUID fileId = UUID.randomUUID();
        when(jiraRoute.agentName()).thenReturn("jira");
        when(chatMessageService.latestAttachments(chatId, userId)).thenReturn(List.of(new ChatAttachmentSummary(fileId,
                UUID.randomUUID(), "shot.png", null, "image/png", 2048, true, null, false, null)));
        when(a2aStickyAgentService.activate(chatId, "jira")).thenReturn(Mono.empty());
        when(a2aAgentService.delegate(eq(chatId), eq("jira"), anyString(), any(), any(), any())).thenReturn(Flux.just("Attach?"));

        StepVerifier.create(route(new AgentSlashCommand("jira", "jira", "Jira"), "attach this to IB-42", NO_ATTACHMENTS))
                .expectNext("Attach?")
                .verifyComplete();

        verify(a2aAgentService).delegate(eq(chatId), eq("jira"), eq("attach this to IB-42"), any(),
                eq(Map.of("solesonic/attachments", List.of(Map.of("id", fileId.toString(), "fileName", "shot.png",
                        "contentType", "image/png", "sizeBytes", 2048L)))), any());
    }

    /**
     * A remote agent takes a single string, so this is the one route where the described-images
     * block is inlined ahead of the user's words rather than carried separately.
     */
    @Test
    void route_agentSlashCommand_inlinesTheImageBlockAheadOfTheUsersWords() {
        AgentSlashCommand agentCommand = new AgentSlashCommand("weather-agent", "weather-agent", "Weather");

        when(a2aStickyAgentService.activate(chatId, "weather-agent")).thenReturn(Mono.empty());
        when(a2aAgentService.delegate(eq(chatId), eq("weather-agent"), anyString(), any(), any(), any()))
                .thenReturn(Flux.just("a2a-result"));

        StepVerifier.create(route(agentCommand, "what is this?", withImage("sky.png", "an overcast sky")))
                .expectNext("a2a-result")
                .verifyComplete();

        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        verify(a2aAgentService).delegate(eq(chatId), eq("weather-agent"), messageCaptor.capture(), any(), any(), any());

        assertThat(messageCaptor.getValue())
                .contains("sky.png")
                .endsWith("what is this?");
    }

    /**
     * Image prose must not reach a tool's arguments — it turns a search for what the user asked
     * about into a search for whatever the vision model happened to say.
     */
    @Test
    void route_toolSlashCommand_withAttachments_sendsOnlyTheUsersOwnWords() {
        ToolSlashCommand toolCommand = toolSlashCommand();

        when(a2aStickyAgentService.deactivate(chatId)).thenReturn(Mono.empty());
        when(toolCallService.stream(eq(chatId), anyString(), eq(toolCommand), any(), eq(LLM_API_KEY), anyString()))
                .thenReturn(Flux.just("tool-result"));

        StepVerifier.create(route(toolCommand, "search for cats", withImage("cat.png", "a cat")))
                .expectNext("tool-result")
                .verifyComplete();

        verify(toolCallService).stream(chatId, "search for cats", toolCommand, CONTEXT_MAP, LLM_API_KEY, DEFAULT_RULE);
    }

    private Flux<String> route(SlashCommand slashCommand,
                               String message,
                               AttachmentResolution attachments) {

        return slashCommandRouter.route(slashCommand, chatId, userId, message,
                attachments, CONTEXT_MAP, "qwen3-8b", LLM_API_KEY);
    }

    // ---- shared conversation

    private static final java.util.Set<String> SHARED_TOOLS = java.util.Set.of("search", "web_search");

    private Flux<String> routeShared(SlashCommand slashCommand) {
        return slashCommandRouter.routeShared(slashCommand, chatId, userId, "tell me something", NO_ATTACHMENTS, CONTEXT_MAP,
                "openai/gpt-4o", LLM_API_KEY, SHARED_TOOLS);
    }

    @Test
    void routeShared_aToolCommandRunsLikeAPrivateOneWhenItsToolIsAllowlisted() {
        ToolSlashCommand toolCommand = toolSlashCommand();
        when(a2aStickyAgentService.deactivate(chatId)).thenReturn(Mono.empty());
        when(toolCallService.stream(chatId, "tell me something", toolCommand, CONTEXT_MAP, LLM_API_KEY,
                UserTimeZoneRule.forSharedChat(UserPreferencesService.DEFAULT_TIME_ZONE, java.time.Instant.now()))).thenReturn(Flux.just("found"));

        StepVerifier.create(routeShared(toolCommand)).expectNext("found").verifyComplete();
    }

    @Test
    void routeShared_aToolCommandOutsideTheAllowlistIsNeverRun() {
        McpSchema.Tool mcpTool = mock(McpSchema.Tool.class);
        when(mcpTool.name()).thenReturn("gmail_send");
        when(mcpTool.description()).thenReturn("Send mail");

        assertThatThrownBy(() -> routeShared(new ToolSlashCommand(mcpTool)).blockLast()).isInstanceOf(IllegalStateException.class);

        verifyNoInteractions(toolCallService, a2aStickyAgentService);
    }

    @Test
    void routeShared_aLocalToolCommandOutsideTheAllowlistIsNeverRun() {
        assertThatThrownBy(() -> routeShared(new LocalToolSlashCommand("generate_image", "generate_image", "Draw")).blockLast())
                .isInstanceOf(IllegalStateException.class);

        verifyNoInteractions(toolCallService, a2aStickyAgentService);
    }

    @Test
    void routeShared_anAgentCommandIsNeverRunOrPinned() {
        assertThatThrownBy(() -> routeShared(new AgentSlashCommand("feud", "feud", "Family feud")).blockLast())
                .isInstanceOf(IllegalStateException.class);

        verifyNoInteractions(a2aAgentService, a2aStickyAgentService);
    }

    @Test
    void routeShared_theModelCommandIsNeverRouted() {
        assertThatThrownBy(() -> routeShared(new ModelSlashCommand()).blockLast()).isInstanceOf(IllegalStateException.class);

        verifyNoInteractions(a2aStickyAgentService, chatClient, toolCallService);
    }

    /**
     * A listed prompt runs for the whole room, so it retrieves from the conversation and the global corpus
     * only and may call only the allowlisted tools, never the sender's library or every tool the server has.
     */
    @Test
    void routeShared_aPromptCommandRetrievesSharedAndOffersOnlyTheAllowlistedTools() {
        PromptSlashCommand promptCommand = new PromptSlashCommand("/ask", "ask", "Ask a question");
        McpSchema.PromptMessage userMessage = new McpSchema.PromptMessage(McpSchema.Role.USER,
                new McpSchema.TextContent(null, "tell me something", null));
        when(mcpClient.getPrompt(any(McpSchema.GetPromptRequest.class)))
                .thenReturn(new McpSchema.GetPromptResult(null, List.of(userMessage), null));
        when(a2aStickyAgentService.deactivate(chatId)).thenReturn(Mono.empty());
        ToolCallback allowed = mock(ToolCallback.class);
        when(mcpIdentityProvider.getToolCallbacks(SHARED_TOOLS)).thenReturn(List.of(allowed));
        when(vectorStoreService.sharedRetrievalAugmentationAdvisor(chatId, LLM_API_KEY)).thenReturn(mock(Advisor.class));
        when(chatClient.prompt(any(Prompt.class))).thenReturn(requestSpec);
        when(requestSpec.tools(any())).thenReturn(requestSpec);
        lenient().when(requestSpec.advisors(ArgumentMatchers.<Consumer<ChatClient.AdvisorSpec>>any())).thenReturn(requestSpec);
        lenient().when(requestSpec.advisors(ArgumentMatchers.<Advisor>any())).thenReturn(requestSpec);
        when(requestSpec.toolContext(any())).thenReturn(requestSpec);
        when(requestSpec.options(any())).thenReturn(requestSpec);
        when(requestSpec.stream()).thenReturn(streamResponseSpec);
        when(streamResponseSpec.chatResponse()).thenReturn(
                Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("answer"))))));

        StepVerifier.create(routeShared(promptCommand)).expectNext("answer").verifyComplete();

        verify(vectorStoreService).sharedRetrievalAugmentationAdvisor(chatId, LLM_API_KEY);
        verify(vectorStoreService, org.mockito.Mockito.never()).retrievalAugmentationAdvisor(any(), any(), any());
        verify(mcpIdentityProvider, org.mockito.Mockito.never()).getToolCallbacks();
        verify(requestSpec).tools((Object[]) new ToolCallback[]{allowed});
    }

    private static final Map<String, Object> DENVER_CONTEXT = Map.of("userToken", "token-abc", "solesonic/timeZone", "America/Denver");

    private Prompt promptCommandWith(Map<String, Object> contextMap) {
        McpSchema.PromptMessage userMessage = new McpSchema.PromptMessage(McpSchema.Role.USER,
                new McpSchema.TextContent(null, "tell me something", null));
        when(mcpClient.getPrompt(any(McpSchema.GetPromptRequest.class)))
                .thenReturn(new McpSchema.GetPromptResult(null, List.of(userMessage), null));
        when(a2aStickyAgentService.deactivate(chatId)).thenReturn(Mono.empty());
        stubPromptChain(Flux.just("answer"));

        StepVerifier.create(slashCommandRouter.route(new PromptSlashCommand("/ask", "ask", "Ask a question"), chatId, userId,
                        "tell me something", NO_ATTACHMENTS, contextMap, "openai/gpt-4o", LLM_API_KEY))
                .expectNext("answer")
                .verifyComplete();

        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.captor();
        verify(chatClient).prompt(prompt.capture());

        return prompt.getValue();
    }

    @Test
    void route_promptSlashCommand_leadsWithTheTimeZoneRule() {
        Prompt prompt = promptCommandWith(DENVER_CONTEXT);

        assertThat(prompt.getInstructions()).hasSize(2);
        assertThat(prompt.getInstructions().getFirst()).isInstanceOf(SystemMessage.class);
        assertThat(prompt.getInstructions().getFirst().getText()).contains("The user's time zone is America/Denver");
    }

    @Test
    void route_promptSlashCommand_withNoZoneInTheContextUsesTheDefault() {
        assertThat(promptCommandWith(CONTEXT_MAP).getInstructions().getFirst().getText()).contains("The user's time zone is America/New_York");
    }

    @Test
    void route_toolCommands_areGivenTheRuleForTheirKindOfChat() {
        ToolSlashCommand toolCommand = toolSlashCommand();
        when(a2aStickyAgentService.deactivate(chatId)).thenReturn(Mono.empty());
        when(toolCallService.stream(eq(chatId), anyString(), eq(toolCommand), any(), eq(LLM_API_KEY), anyString()))
                .thenReturn(Flux.just("done"));

        slashCommandRouter.route(toolCommand, chatId, userId, "q", NO_ATTACHMENTS, DENVER_CONTEXT, "m", LLM_API_KEY).blockLast();
        slashCommandRouter.routeShared(toolCommand, chatId, userId, "q", NO_ATTACHMENTS, DENVER_CONTEXT, "m", LLM_API_KEY,
                java.util.Set.of("search")).blockLast();

        ArgumentCaptor<String> rule = ArgumentCaptor.captor();
        verify(toolCallService, org.mockito.Mockito.times(2)).stream(eq(chatId), anyString(), eq(toolCommand), any(), eq(LLM_API_KEY), rule.capture());
        assertThat(rule.getAllValues().get(0)).contains("The user's time zone is America/Denver");
        assertThat(rule.getAllValues().get(1)).contains("America/Denver, its owner's time zone").doesNotContain("The user's");
    }
}
