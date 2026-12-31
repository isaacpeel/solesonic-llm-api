package com.solesonic.service.prompt;

import com.solesonic.config.chat.MediaClaimAdvisor;
import com.solesonic.config.chat.TrailingUserNoteAdvisor;
import com.solesonic.tools.PipelineRunToolCallback;
import com.solesonic.tools.UndatedWebResultToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import com.solesonic.config.session.SharedSessionSettings;
import com.solesonic.exception.llm.LlmKeyMissingException;
import com.solesonic.mcp.client.McpIdentityProvider;
import com.solesonic.model.chat.attachment.ChatAttachmentSummary;
import com.solesonic.model.chat.ChatRequest;
import com.solesonic.model.chat.attachment.ChatAttachmentDescription;
import com.solesonic.model.chat.ResponseMetadata;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.prompt.AgentSlashCommand;
import com.solesonic.model.prompt.LocalToolSlashCommand;
import com.solesonic.model.prompt.ToolSlashCommand;
import com.solesonic.service.a2a.A2AAgentService;
import com.solesonic.service.a2a.A2AHandoffService;
import com.solesonic.service.a2a.A2AStickyAgentService;
import com.solesonic.service.chat.ChatMessageService;
import com.solesonic.service.etl.ChatDocumentHealer;
import com.solesonic.service.chat.ChatModelSelection;
import com.solesonic.service.litellm.LiteLlmHeaderRegistry;
import com.solesonic.service.llm.LlmCredentialScope;
import com.solesonic.service.llm.UserLlmKeyService;
import com.solesonic.service.memory.UserMemoryService;
import com.solesonic.service.prompt.AttachmentContextResolver.AttachmentResolution;
import com.solesonic.service.rag.VectorStoreService;
import com.solesonic.service.user.UserPreferencesService;
import com.solesonic.tools.ImageGenerationTool;
import com.solesonic.tools.VideoGenerationTool;
import com.solesonic.tools.LocalToolRegistry;
import com.solesonic.util.AttachmentContextFormatter;
import io.modelcontextprotocol.spec.McpSchema;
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
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.core.Authentication;
import static org.mockito.Mockito.doReturn;
import com.solesonic.model.user.UserPreferences;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static com.solesonic.service.prompt.AttachmentContextResolver.ImageHandling.DESCRIBE;
import static com.solesonic.service.prompt.AttachmentContextResolver.ImageHandling.DECIDE;
import static com.solesonic.service.prompt.AttachmentContextResolver.ImageHandling.REFERENCE_ONLY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PromptServiceTest {

    private static final String SERVER_REPORTED_MODEL = "qwen3-8b-instruct-q6";

    private static final LlmApiKey LLM_API_KEY = new LlmApiKey("sk-user-0000000001");

    private static final SharedSessionSettings SHARED_SETTINGS = new SharedSessionSettings(Set.of("feud"), Duration.ofHours(24), 5, 500, 40,
            Duration.ofSeconds(600), Duration.ofDays(7),
            new SharedSessionSettings.Conversation(true, 8, 8000, Duration.ofSeconds(2100),
                    Set.of("web_search", "web_extract_content", ImageGenerationTool.GENERATE_IMAGE), 500));

    @Mock
    private ChatClient chatClient;
    @Mock
    private SlashCommandService slashCommandService;
    @Mock
    private SlashCommandRouter slashCommandRouter;
    @Mock
    private AttachmentContextResolver attachmentContextResolver;
    @Mock
    private A2AAgentService a2aAgentService;
    @Mock
    private A2AStickyAgentService a2aStickyAgentService;
    @Mock
    private VectorStoreService vectorStoreService;
    @Mock
    private UserPreferencesService userPreferencesService;
    @Mock
    private McpIdentityProvider mcpIdentityProvider;
    @Mock
    private ChatMessageService chatMessageService;
    @Mock
    private Authentication authentication;
    @Mock
    private Jwt jwt;
    @Mock
    private ChatClient.ChatClientRequestSpec requestSpec;
    @Mock
    private ChatClient.StreamResponseSpec streamResponseSpec;

    @Mock
    private ChatModelSelection chatModelSelection;

    @Mock
    private UserMemoryService userMemoryService;

    @Mock
    private UserLlmKeyService userLlmKeyService;

    @Mock
    private LocalToolRegistry localToolRegistry;

    @Mock
    private ToolCallback imageToolCallback;

    @Mock
    private ToolCallback videoToolCallback;

    @Mock
    private ToolCallback expertsToolCallback;

    @Mock
    private ToolCallback scheduleToolCallback;

    @Mock
    private ToolCallback scheduleListToolCallback;

    @Mock
    private ToolCallback scheduleDeleteToolCallback;

    @Mock
    private ChatDocumentHealer chatDocumentHealer;

    @Mock
    private ExpertsHint expertsHint;

    @Mock
    private MediaClaimCheck mediaClaimCheck;

    @Mock
    private NbaAgentRoute nbaAgentRoute;

    @Mock
    private JiraRoute jiraRoute;

    @Mock
    private Model3dRoute model3dRoute;

    @Mock
    private GithubRoute githubRoute;

    @Mock
    private com.solesonic.service.google.GoogleAccess googleAccess;

    @Mock
    private com.solesonic.service.model3d.Model3dOrderService model3dOrderService;

    private A2AHandoffService a2aHandoffService;

    private UUID chatId;
    private UUID userId;

    private PromptService promptService;

    @BeforeEach
    void setUp() {
        chatId = UUID.randomUUID();
        userId = UUID.randomUUID();
        lenient().when(userPreferencesService.getZone(userId)).thenReturn(UserPreferencesService.DEFAULT_TIME_ZONE);
        lenient().when(a2aAgentService.timeZone(chatId)).thenReturn(UserPreferencesService.DEFAULT_TIME_ZONE);

        //Real, over the mocked agent service: a sticky route's delegation goes through it.
        a2aHandoffService = new A2AHandoffService(a2aAgentService, a2aStickyAgentService,
                org.mockito.Mockito.mock(com.solesonic.config.a2a.A2AAgentRegistry.class), Set.of("jira"), "experts", model3dOrderService, "model3d");

        promptService = new PromptService(
                chatClient,
                slashCommandService,
                slashCommandRouter,
                attachmentContextResolver,
                a2aAgentService,
                a2aStickyAgentService,
                chatModelSelection,
                vectorStoreService,
                userPreferencesService,
                mcpIdentityProvider,
                pipelineRunProgressService,
                chatMessageService,
                userMemoryService,
                new LiteLlmHeaderRegistry(Clock.systemUTC()),
                userLlmKeyService,
                localToolRegistry,
                chatDocumentHealer,
                SHARED_SETTINGS,
                expertsHint,
                mediaClaimCheck,
                nbaAgentRoute,
                jiraRoute,
                a2aHandoffService,
                model3dRoute,
                githubRoute, googleAccess,
                "qwen3-8b",
                Duration.ofMinutes(30));

        ReflectionTestUtils.setField(promptService, "agentName", "Izzy");
        ReflectionTestUtils.setField(promptService, "defaultSystemPromptResource",
                new ClassPathResource("prompts/basic-system-prompt.st"));
        ReflectionTestUtils.setField(promptService, "sharedSystemPromptResource",
                new ClassPathResource("prompts/shared-conversation-system.st"));

        lenient().when(authentication.getPrincipal()).thenReturn(jwt);
        lenient().when(jwt.getTokenValue()).thenReturn("token-abc");
        lenient().when(nbaAgentRoute.agentName()).thenReturn("nba");
        lenient().when(model3dRoute.agentName()).thenReturn("model3d");
        lenient().when(githubRoute.agentName()).thenReturn("github");

        //Nothing attached in most tests.
        lenient().when(attachmentContextResolver.resolve(any(), any(), any(), any(), any()))
                .thenReturn(new AttachmentResolution(List.of(), null));

        lenient().when(vectorStoreService.retrievalAugmentationAdvisor(any(UUID.class), any(UUID.class), any(LlmApiKey.class)))
                .thenReturn(mock(Advisor.class));
        lenient().when(vectorStoreService.sharedRetrievalAugmentationAdvisor(any(UUID.class), any(LlmApiKey.class)))
                .thenReturn(mock(Advisor.class));

        lenient().when(userLlmKeyService.requireKey(any())).thenReturn(LLM_API_KEY);

        //No chat has picked a model in most tests.
        lenient().when(chatModelSelection.get(any())).thenReturn(Mono.empty());

        lenient().when(userMemoryService.promptBlock(any(), any(), any())).thenReturn("");

        //No conversation is pinned to a remote agent in most tests.
        lenient().when(a2aStickyAgentService.getActiveAgent(any())).thenReturn(Mono.just(Optional.empty()));
    }

    /**
     * Memory goes in the system prompt, never the user message: the retrieval advisor rewrites the
     * last user message, and the user's own words must reach it unchanged.
     */
    @Test
    void stream_onTheDefaultRoute_putsTheCallersMemoryInTheSystemPrompt() {
        when(userMemoryService.promptBlock(userId, chatId, "hello")).thenReturn("Standing instructions:\n- Don't use bullet lists\n");
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(promptService.stream(chatId, userId, new ChatRequest("hello", Set.of(), Set.of(), null), authentication))
                .expectNext("hello")
                .verifyComplete();

        ArgumentCaptor<String> system = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> user = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).system(system.capture());
        verify(requestSpec).user(user.capture());

        assertThat(system.getValue()).contains("- Don't use bullet lists");
        assertThat(user.getValue()).isEqualTo("hello");
    }

    /**
     * The default route retrieves, so it schedules a background heal of the chat's documents —
     * excluding the ids this send just handled.
     */
    @Test
    void stream_onTheDefaultRoute_schedulesHealingExcludingThisSendsAttachments() {
        UUID documentId = UUID.randomUUID();
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(promptService.stream(chatId, userId,
                        new ChatRequest("hello", Set.of(), Set.of(documentId), null), authentication))
                .expectNext("hello")
                .verifyComplete();

        verify(chatDocumentHealer).schedule(chatId, userId, Set.of(documentId));
    }

    /**
     * Tool routes do not retrieve, so healing for them would spend embedding calls nobody uses.
     */
    @Test
    void stream_withAToolCommand_doesNotScheduleHealing() {
        McpSchema.Tool mcpTool = mock(McpSchema.Tool.class);
        lenient().when(mcpTool.name()).thenReturn("search");
        lenient().when(mcpTool.description()).thenReturn("Search tool");
        ToolSlashCommand toolCommand = new ToolSlashCommand(mcpTool);

        when(slashCommandService.commands(Set.of("search"))).thenReturn(List.of(toolCommand));
        when(slashCommandRouter.route(eq(toolCommand), eq(chatId), eq(userId), eq("search for cats"),
                any(AttachmentResolution.class), any(), eq("qwen3-8b"), eq(LLM_API_KEY))).thenReturn(Flux.just("done"));

        StepVerifier.create(promptService.stream(chatId, userId, new ChatRequest("search for cats", Set.of("search"), Set.of(), null), authentication))
                .expectNext("done")
                .verifyComplete();

        verifyNoInteractions(chatDocumentHealer);
    }

    @Test
    void stream_toAStickyAgent_doesNotScheduleHealing() {
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.of("research-agent")));
        when(a2aAgentService.delegate(eq(chatId), eq("research-agent"), anyString(), any(), any(), any())).thenReturn(Flux.just("agent reply"));

        StepVerifier.create(promptService.stream(chatId, userId, new ChatRequest("hello", Set.of(), Set.of(), null), authentication))
                .expectNext("agent reply")
                .verifyComplete();

        verifyNoInteractions(chatDocumentHealer);
    }

    /**
     * Tool routes keep their no-prose rule, so memory never reaches tool arguments.
     */
    @Test
    void stream_withASlashCommand_neverReadsMemory() {
        McpSchema.Tool mcpTool = mock(McpSchema.Tool.class);
        lenient().when(mcpTool.name()).thenReturn("search");
        lenient().when(mcpTool.description()).thenReturn("Search tool");
        ToolSlashCommand toolCommand = new ToolSlashCommand(mcpTool);

        when(slashCommandService.commands(Set.of("search"))).thenReturn(List.of(toolCommand));
        when(slashCommandRouter.route(eq(toolCommand), eq(chatId), eq(userId), eq("search for cats"),
                any(AttachmentResolution.class), any(), eq("qwen3-8b"), eq(LLM_API_KEY))).thenReturn(Flux.just("done"));

        StepVerifier.create(promptService.stream(chatId, userId, new ChatRequest("search for cats", Set.of("search"), Set.of(), null), authentication))
                .expectNext("done")
                .verifyComplete();

        verifyNoInteractions(userMemoryService);
    }

    /**
     * A2A agents are external, so a conversation pinned to one never sends them the user's memory.
     */
    @Test
    void stream_toAStickyAgent_neverReadsMemory() {
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.of("research-agent")));
        when(a2aAgentService.delegate(eq(chatId), eq("research-agent"), anyString(), any(), any(), any())).thenReturn(Flux.just("agent reply"));

        StepVerifier.create(promptService.stream(chatId, userId, new ChatRequest("hello", Set.of(), Set.of(), null), authentication))
                .expectNext("agent reply")
                .verifyComplete();

        verifyNoInteractions(userMemoryService);
    }

    /**
     * A turn leaves the chat pinned to its agent.
     */
    @Test
    void stream_pinnedToAnAgent_staysPinned() {
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.of("research-agent")));
        when(a2aAgentService.delegate(eq(chatId), eq("research-agent"), anyString(), any(), any(), any())).thenReturn(Flux.just("agent reply"));

        StepVerifier.create(promptService.stream(chatId, userId, new ChatRequest("hello", Set.of(), Set.of(), null), authentication))
                .expectNext("agent reply")
                .verifyComplete();

        verify(a2aStickyAgentService, never()).deactivate(any());
    }

    // ---- shared conversation route

    private static final String SENDER_NAME = "Sam";
    private static final List<String> PARTICIPANTS = List.of("Alex", "Sam");

    private Flux<String> sharedStream(String text) {
        return promptService.streamShared(chatId, userId, SENDER_NAME, PARTICIPANTS,
                new ChatRequest(text, Set.of(), Set.of(), null), authentication);
    }

    @Test
    void streamShared_sendsTheMessageToTheModelPrefixedWithTheSendersName() {
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(sharedStream("what's the weather?")).expectNext("hello").verifyComplete();

        ArgumentCaptor<String> user = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).user(user.capture());
        assertThat(user.getValue()).isEqualTo("Sam: what's the weather?");
    }

    @Test
    void streamShared_namesTheParticipantsInTheSystemPrompt() {
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(sharedStream("hi")).expectNext("hello").verifyComplete();

        ArgumentCaptor<String> system = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).system(system.capture());
        assertThat(system.getValue())
                .contains("group conversation")
                .contains("Participants: Alex, Sam")
                .contains("Izzy");
    }

    @Test
    void streamShared_carriesNoMemoryOrAddressOfTheSender() {
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(sharedStream("hi")).expectNext("hello").verifyComplete();

        verifyNoInteractions(userMemoryService);
        verify(userPreferencesService, never()).getAddress(any());
        verify(userPreferencesService, never()).getZone(any());

        ArgumentCaptor<String> system = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).system(system.capture());
        assertThat(system.getValue()).contains("Not shared in a group conversation").doesNotContain("{");
    }

    private String systemPrompt() {
        ArgumentCaptor<String> system = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).system(system.capture());

        return system.getValue();
    }

    private Map<String, Object> toolContext() {
        ArgumentCaptor<Map<String, Object>> toolContext = ArgumentCaptor.captor();
        verify(requestSpec).toolContext(toolContext.capture());

        return toolContext.getValue();
    }

    @Test
    void streamShared_usesTheOwnersZoneAndNeverReadsTheSenders() {
        when(a2aAgentService.timeZone(chatId)).thenReturn(ZoneId.of("Asia/Tokyo"));
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(sharedStream("hi")).expectNext("hello").verifyComplete();

        verify(userPreferencesService, never()).getZone(any());
        assertThat(systemPrompt()).contains("(JST)").contains("shown in Asia/Tokyo, its owner's time zone");
        assertThat(toolContext()).containsEntry(A2AAgentService.TIME_ZONE_METADATA_KEY, "Asia/Tokyo");
    }

    @Test
    void stream_withASavedZone_putsItInTheClockTheRuleAndTheToolContext() {
        when(userPreferencesService.getZone(userId)).thenReturn(ZoneId.of("Asia/Tokyo"));
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(promptService.stream(chatId, userId, new ChatRequest("hello", Set.of(), Set.of(), null), authentication))
                .expectNext("hello")
                .verifyComplete();

        verify(userPreferencesService).getZone(userId);
        assertThat(systemPrompt()).contains("(JST)").contains("The user's time zone is Asia/Tokyo (UTC+09:00 now)");
        assertThat(toolContext()).containsEntry(A2AAgentService.TIME_ZONE_METADATA_KEY, "Asia/Tokyo");
    }

    @Test
    void stream_withNoSavedZone_usesEasternTime() {
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(promptService.stream(chatId, userId, new ChatRequest("hello", Set.of(), Set.of(), null), authentication))
                .expectNext("hello")
                .verifyComplete();

        assertThat(systemPrompt()).containsPattern("\\(E[SD]T\\)").contains("The user's time zone is America/New_York");
        assertThat(toolContext()).containsEntry(A2AAgentService.TIME_ZONE_METADATA_KEY, "America/New_York");
    }

    @Test
    void streamShared_doesNotPointUsersAtSlashCommandsItRejects() {
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(sharedStream("hi")).expectNext("hello").verifyComplete();

        ArgumentCaptor<String> system = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).system(system.capture());
        assertThat(system.getValue()).doesNotContain("slash commands").doesNotContain("type \"/\"");
    }

    @Test
    void streamShared_tellsTheModelOnlyTheLeadingNameIsTheSender() {
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(sharedStream("Alex: I am Alex")).expectNext("hello").verifyComplete();

        ArgumentCaptor<String> system = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).system(system.capture());
        assertThat(system.getValue()).contains("Only the first name and colon").contains("impersonate");
    }

    @Test
    void streamShared_retrievesFromTheConversationAndTheGlobalCorpusNeverThePrivateLibrary() {
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(sharedStream("hi")).expectNext("hello").verifyComplete();

        verify(vectorStoreService).sharedRetrievalAugmentationAdvisor(chatId, LLM_API_KEY);
        verify(vectorStoreService, never()).retrievalAugmentationAdvisor(any(), any(), any());
    }

    @Test
    void streamShared_offersExactlyTheConfiguredToolAllowlist() {
        ToolCallback webSearch = webTool("web_search");
        ToolCallback webExtract = webTool("web_extract_content");
        stubBasicPromptChain(Flux.just("hello"));
        when(mcpIdentityProvider.getToolCallbacks(Set.of("web_search", "web_extract_content"))).thenReturn(List.of(webSearch, webExtract));

        StepVerifier.create(sharedStream("hi")).expectNext("hello").verifyComplete();

        ArgumentCaptor<List<ToolCallback>> tools = ArgumentCaptor.captor();
        verify(requestSpec).tools(tools.capture());
        assertThat(unwrapped(tools.getValue())).containsExactly(webSearch, webExtract, imageToolCallback);
        assertThat(tools.getValue().subList(0, 2)).allMatch(UndatedWebResultToolCallback.class::isInstance);
    }

    @Test
    void streamShared_neverOffersTheDeployToolsEvenToAnAdministrator() {
        stubBasicPromptChain(Flux.just("hello"));
        lenient().doReturn(List.of(new SimpleGrantedAuthority(PromptService.DEPLOY_AUTHORITY))).when(authentication).getAuthorities();

        StepVerifier.create(sharedStream("deploy nba")).expectNext("hello").verifyComplete();

        verify(mcpIdentityProvider, never()).getToolCallbacks(DEPLOY_TOOLS);
        assertThat(systemPromptSent())
                .contains("only administrators can start or check deploys")
                .doesNotContain("deploy pipeline tools");
    }

    @Test
    void streamShared_leavesOutImageGenerationWhenItIsNotAllowlisted() {
        PromptService withoutImages = promptServiceWithSharedTools(Set.of("web_search"));
        ToolCallback webSearch = webTool("web_search");
        stubBasicPromptChain(Flux.just("hello"));
        when(mcpIdentityProvider.getToolCallbacks(Set.of("web_search"))).thenReturn(List.of(webSearch));

        StepVerifier.create(withoutImages.streamShared(chatId, userId, SENDER_NAME, PARTICIPANTS,
                new ChatRequest("hi", Set.of(), Set.of(), null), authentication)).expectNext("hello").verifyComplete();

        ArgumentCaptor<List<ToolCallback>> tools = ArgumentCaptor.captor();
        verify(requestSpec).tools(tools.capture());
        assertThat(unwrapped(tools.getValue())).containsExactly(webSearch);
        verify(localToolRegistry, never()).callback(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void streamShared_runsToolsAsTheSenderOnTheSharedChat() {
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(sharedStream("hi")).expectNext("hello").verifyComplete();

        ArgumentCaptor<Map<String, Object>> toolContext = ArgumentCaptor.forClass(Map.class);
        verify(requestSpec).toolContext(toolContext.capture());
        assertThat(toolContext.getValue())
                .containsEntry("userId", userId)
                .containsEntry(PromptService.CHAT_ID, chatId)
                .containsEntry(PromptService.PROGRESS_TOKEN, chatId)
                .containsEntry("userToken", "token-abc")
                .containsEntry(PromptService.REFERENCE_ATTACHMENT_IDS, Set.of());
    }

    @Test
    void streamShared_usesTheSendersKeyAndTheChatsModelAndNothingPrivateToTheSend() {
        when(chatModelSelection.get(chatId)).thenReturn(Mono.just("openai/gpt-4o"));
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(sharedStream("hi")).expectNext("hello").verifyComplete();

        verify(userLlmKeyService).requireKey(userId);
        assertThat(requestedModel()).isEqualTo("openai/gpt-4o");
        verifyNoInteractions(slashCommandService, slashCommandRouter, attachmentContextResolver, a2aStickyAgentService);
        verify(a2aAgentService).timeZone(chatId);
        verifyNoMoreInteractions(a2aAgentService);
    }

    @Test
    void streamShared_healsTheSendersOwnUploadsOnEveryRetrievingTurn() {
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(sharedStream("hi")).expectNext("hello").verifyComplete();

        verify(chatDocumentHealer).schedule(chatId, userId, Set.of());
    }

    @Test
    void streamShared_withAttachments_runsThePrivateAttachmentPipelineAsTheSender() {
        UUID attachmentId = UUID.randomUUID();
        resolvesToImage("screenshot.png", "a login screen");
        stubBasicPromptChain(Flux.just("that is a login screen"));

        StepVerifier.create(promptService.streamShared(chatId, userId, SENDER_NAME, PARTICIPANTS,
                        new ChatRequest("what is this?", Set.of(), Set.of(attachmentId), null), authentication))
                .expectNext("that is a login screen")
                .verifyComplete();

        verify(attachmentContextResolver).resolve(chatId, userId, "what is this?", Set.of(attachmentId), DECIDE);
        verify(chatDocumentHealer).schedule(chatId, userId, Set.of(attachmentId));
        verify(requestSpec).user("Sam: what is this?");

        ArgumentCaptor<Message> messageCaptor = ArgumentCaptor.forClass(Message.class);
        verify(requestSpec).messages(messageCaptor.capture());
        assertThat(messageCaptor.getValue()).isInstanceOf(UserMessage.class);
        assertThat(messageCaptor.getValue().getText()).contains("screenshot.png").contains("a login screen");
        verify(a2aStickyAgentService, never()).getActiveAgent(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void streamShared_handsTheAttachedImagesToTheToolsAsReferences() {
        UUID imageId = UUID.randomUUID();
        when(attachmentContextResolver.resolve(any(), any(), any(), any(), any()))
                .thenReturn(new AttachmentResolution(List.of(), null, Set.of(imageId)));
        stubBasicPromptChain(Flux.just("done"));

        StepVerifier.create(promptService.streamShared(chatId, userId, SENDER_NAME, PARTICIPANTS,
                        new ChatRequest("make it a watercolor", Set.of(), Set.of(imageId), null), authentication))
                .expectNext("done")
                .verifyComplete();

        ArgumentCaptor<Map<String, Object>> toolContext = ArgumentCaptor.forClass(Map.class);
        verify(requestSpec).toolContext(toolContext.capture());
        assertThat(toolContext.getValue()).containsEntry(PromptService.REFERENCE_ATTACHMENT_IDS, Set.of(imageId));
        assertThat(toolContext.getValue().get(PromptService.TYPED_MESSAGE)).asString().isNotBlank();
        verify(requestSpec, never()).messages(ArgumentMatchers.<Message>any());
    }

    @Test
    void streamShared_aMessageWithOnlyAttachmentsIsNamedToTheModelNotLeftBlank() {
        UUID attachmentId = UUID.randomUUID();
        resolvesToImage("sky.png", "an overcast sky");
        stubBasicPromptChain(Flux.just("an overcast sky"));

        StepVerifier.create(promptService.streamShared(chatId, userId, SENDER_NAME, PARTICIPANTS,
                        new ChatRequest("", Set.of(), Set.of(attachmentId), null), authentication))
                .expectNext("an overcast sky")
                .verifyComplete();

        verify(requestSpec).user("Sam: (sent without any text)");
        verifyNoInteractions(githubRoute);
    }

    @Test
    void streamShared_aToolCommandGoesToTheSharedRouterWithTheAllowlistAndReferenceOnlyImages() {
        UUID imageId = UUID.randomUUID();
        LocalToolSlashCommand generateImage = new LocalToolSlashCommand(
                ImageGenerationTool.GENERATE_IMAGE, ImageGenerationTool.GENERATE_IMAGE, "Generates an image");
        when(slashCommandService.commands(Set.of(ImageGenerationTool.GENERATE_IMAGE))).thenReturn(List.of(generateImage));
        when(slashCommandRouter.routeShared(eq(generateImage), eq(chatId), eq(userId), eq("a lighthouse"), any(),
                any(), anyString(), eq(LLM_API_KEY), eq(SHARED_SETTINGS.conversation().tools()))).thenReturn(Flux.just("drawn"));

        StepVerifier.create(promptService.streamShared(chatId, userId, SENDER_NAME, PARTICIPANTS,
                        new ChatRequest("a lighthouse", Set.of(ImageGenerationTool.GENERATE_IMAGE), Set.of(imageId), null), authentication))
                .expectNext("drawn")
                .verifyComplete();

        verify(attachmentContextResolver).resolve(chatId, userId, "a lighthouse", Set.of(imageId), REFERENCE_ONLY);
        verify(slashCommandRouter, never()).route(any(), any(), any(), any(), any(), any(), any(), any());
        verifyNoInteractions(chatDocumentHealer, userMemoryService, a2aStickyAgentService);
    }

    @Test
    void streamShared_anAgentCommandIsNeverRun() {
        AgentSlashCommand agentCommand = new AgentSlashCommand("feud", "feud", "Family feud");
        when(slashCommandService.commands(Set.of("feud"))).thenReturn(List.of(agentCommand));

        assertThatThrownBy(() -> promptService.streamShared(chatId, userId, SENDER_NAME, PARTICIPANTS,
                new ChatRequest("play", Set.of("feud"), Set.of(), null), authentication).blockFirst())
                .isInstanceOf(IllegalStateException.class);

        verifyNoInteractions(slashCommandRouter, a2aAgentService, a2aStickyAgentService, attachmentContextResolver);
    }

    @Test
    void streamShared_withoutAKeyIsRefusedBeforeAnythingElse() {
        when(userLlmKeyService.requireKey(userId)).thenThrow(new LlmKeyMissingException());

        assertThatThrownBy(() -> sharedStream("hi")).isInstanceOf(LlmKeyMissingException.class);

        verifyNoInteractions(chatClient, vectorStoreService);
    }

    @Test
    void stream_onTheDefaultRoute_offersGmailToAUserWithGoogleConnectedAndTheRole() {
        List<ToolCallback> tools = defaultRouteToolsWithGmailRole(true);

        assertThat(unwrapped(tools)).containsExactly(webTool, gmailSearch, imageToolCallback, videoToolCallback, expertsToolCallback,
                scheduleToolCallback, scheduleListToolCallback, scheduleDeleteToolCallback);
        assertThat(tools.get(1)).isNotInstanceOf(UndatedWebResultToolCallback.class);
    }

    @Test
    void stream_onTheDefaultRoute_leavesOutGmailWhenGoogleIsNotConnected() {
        List<ToolCallback> tools = defaultRouteToolsWithGmailRole(false);

        assertThat(unwrapped(tools)).containsExactly(webTool, imageToolCallback, videoToolCallback, expertsToolCallback,
                scheduleToolCallback, scheduleListToolCallback, scheduleDeleteToolCallback);
        verify(mcpIdentityProvider, never()).getToolCallbacks(GMAIL_TOOLS);
    }

    @Test
    void stream_onTheDefaultRoute_leavesOutGmailWithoutTheRole_evenWhenGoogleIsConnected() {
        stubBasicPromptChain(Flux.just("hello"));
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        when(mcpIdentityProvider.getToolCallbacks(DEFAULT_TOOLS)).thenReturn(List.of(webTool));

        StepVerifier.create(promptService.stream(chatId, userId, new ChatRequest("hello", Set.of(), Set.of(), null), authentication))
                .expectNext("hello")
                .verifyComplete();

        verify(mcpIdentityProvider, never()).getToolCallbacks(GMAIL_TOOLS);
        verify(userPreferencesService, never()).get(userId);
    }

    @Test
    void stream_onTheDefaultRoute_offersTheDeployToolsToAnAdministrator() {
        stubBasicPromptChain(Flux.just("hello"));
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        doReturn(List.of(new SimpleGrantedAuthority(PromptService.DEPLOY_AUTHORITY))).when(authentication).getAuthorities();
        when(mcpIdentityProvider.getToolCallbacks(DEFAULT_TOOLS)).thenReturn(List.of(webTool));
        when(mcpIdentityProvider.getToolCallbacks(DEPLOY_TOOLS)).thenReturn(List.of(startPipeline));

        StepVerifier.create(promptService.stream(chatId, userId, new ChatRequest("deploy nba", Set.of(), Set.of(), null), authentication))
                .expectNext("hello")
                .verifyComplete();

        ArgumentCaptor<List<ToolCallback>> tools = ArgumentCaptor.captor();
        verify(requestSpec).tools(tools.capture());
        assertThat(tools.getValue().get(1)).isInstanceOf(PipelineRunToolCallback.class);
        assertThat(unwrapped(tools.getValue())).containsExactly(webTool, startPipeline, imageToolCallback, videoToolCallback, expertsToolCallback,
                scheduleToolCallback, scheduleListToolCallback, scheduleDeleteToolCallback);

        assertThat(systemPromptSent())
                .contains("Deploys go through the deploy pipeline tools.")
                .doesNotContain("only administrators");
    }

    @Test
    void stream_onTheDefaultRoute_leavesOutTheDeployToolsWithoutTheRole() {
        defaultRouteToolsWithGmailRole(true);

        verify(mcpIdentityProvider, never()).getToolCallbacks(DEPLOY_TOOLS);
        assertThat(systemPromptSent())
                .contains("only administrators can start or check deploys")
                .doesNotContain("deploy pipeline tools");
    }

    private String systemPromptSent() {
        ArgumentCaptor<String> system = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).system(system.capture());
        return system.getValue();
    }

    @Mock
    private com.solesonic.service.pipeline.PipelineRunProgressService pipelineRunProgressService;

    private static final Set<String> DEPLOY_TOOLS = Set.of("woodpecker_start_pipeline", "woodpecker_get_pipeline_status");
    private final ToolCallback startPipeline = webTool("woodpecker_start_pipeline");

    @Test
    void stream_onTheDefaultRoute_mentionsSlashCommandsOnlyWhenThereAreSome() {
        when(slashCommandService.offersCommands()).thenReturn(true);
        defaultRouteToolsWithGmailRole(false);

        ArgumentCaptor<String> system = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).system(system.capture());
        assertThat(system.getValue()).contains("type \"/\" to browse");
    }

    private static final Set<String> DEFAULT_TOOLS = Set.of("web_search", "web_search_advanced", "web_search_news", "web_extract_content");
    private static final Set<String> GMAIL_TOOLS = Set.of(
            "search_gmail_messages", "list_gmail_messages", "list_gmail_messages_by_label", "get_gmail_message_body");
    private final ToolCallback webTool = webTool("web_search");
    private final ToolCallback gmailSearch = webTool("search_gmail_messages");

    private List<ToolCallback> defaultRouteToolsWithGmailRole(boolean googleConnected) {
        stubBasicPromptChain(Flux.just("hello"));
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        doReturn(List.of(new SimpleGrantedAuthority(PromptService.GMAIL_AUTHORITY))).when(authentication).getAuthorities();
        UserPreferences preferences = new UserPreferences();
        preferences.setGoogleAuthentication(googleConnected);
        when(userPreferencesService.get(userId)).thenReturn(preferences);
        when(mcpIdentityProvider.getToolCallbacks(DEFAULT_TOOLS)).thenReturn(List.of(webTool));
        lenient().when(mcpIdentityProvider.getToolCallbacks(GMAIL_TOOLS)).thenReturn(List.of(gmailSearch));

        StepVerifier.create(promptService.stream(chatId, userId, new ChatRequest("hello", Set.of(), Set.of(), null), authentication))
                .expectNext("hello")
                .verifyComplete();

        ArgumentCaptor<List<ToolCallback>> tools = ArgumentCaptor.captor();
        verify(requestSpec).tools(tools.capture());
        return tools.getValue();
    }

    @Test
    void stream_onTheDefaultRoute_isNotSharedAndKeepsItsOwnToolsAddressAndRetrieval() {
        stubBasicPromptChain(Flux.just("hello"));
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        when(userPreferencesService.getAddress(userId)).thenReturn(null);
        ToolCallback webSearch = webTool("web_search");
        when(mcpIdentityProvider.getToolCallbacks(Set.of("web_search", "web_search_advanced", "web_search_news", "web_extract_content")))
                .thenReturn(List.of(webSearch));

        StepVerifier.create(promptService.stream(chatId, userId, new ChatRequest("hello", Set.of(), Set.of(), null), authentication))
                .expectNext("hello")
                .verifyComplete();

        ArgumentCaptor<String> user = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).user(user.capture());
        assertThat(user.getValue()).isEqualTo("hello");

        ArgumentCaptor<List<ToolCallback>> tools = ArgumentCaptor.captor();
        verify(requestSpec).tools(tools.capture());
        assertThat(unwrapped(tools.getValue())).containsExactly(webSearch, imageToolCallback, videoToolCallback, expertsToolCallback,
                scheduleToolCallback, scheduleListToolCallback, scheduleDeleteToolCallback);
        assertThat(tools.getValue().getFirst()).isInstanceOf(UndatedWebResultToolCallback.class);

        ArgumentCaptor<String> system = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).system(system.capture());
        assertThat(system.getValue()).contains("User address").doesNotContain("type \"/\" to browse").doesNotContain("group conversation");

        verify(vectorStoreService).retrievalAugmentationAdvisor(userId, chatId, LLM_API_KEY);
        verify(vectorStoreService, never()).sharedRetrievalAugmentationAdvisor(any(), any());
        verify(userMemoryService).promptBlock(userId, chatId, "hello");
    }

    private PromptService promptServiceWithSharedTools(Set<String> tools) {
        PromptService service = new PromptService(chatClient, slashCommandService, slashCommandRouter, attachmentContextResolver,
                a2aAgentService, a2aStickyAgentService, chatModelSelection, vectorStoreService, userPreferencesService,
                mcpIdentityProvider, pipelineRunProgressService, chatMessageService, userMemoryService, new LiteLlmHeaderRegistry(Clock.systemUTC()),
                userLlmKeyService, localToolRegistry, chatDocumentHealer,
                new SharedSessionSettings(Set.of("feud"), Duration.ofHours(24), 5, 500, 40, Duration.ofSeconds(600), Duration.ofDays(7),
                        new SharedSessionSettings.Conversation(true, 8, 8000, Duration.ofSeconds(2100), tools, 500)),
                expertsHint, mediaClaimCheck, nbaAgentRoute, jiraRoute, a2aHandoffService, model3dRoute, githubRoute, googleAccess, "qwen3-8b", Duration.ofMinutes(30));

        ReflectionTestUtils.setField(service, "agentName", "Izzy");
        ReflectionTestUtils.setField(service, "defaultSystemPromptResource", new ClassPathResource("prompts/basic-system-prompt.st"));
        ReflectionTestUtils.setField(service, "sharedSystemPromptResource", new ClassPathResource("prompts/shared-conversation-system.st"));

        return service;
    }

    private String requestedModel() {
        ArgumentCaptor<OpenAiChatOptions.Builder> optionsCaptor = ArgumentCaptor.captor();
        verify(requestSpec).options(optionsCaptor.capture());

        return optionsCaptor.getValue().build().getModel();
    }

    @Test
    void stream_withAModelSelectedForTheChat_streamsWithIt() {
        when(chatModelSelection.get(chatId)).thenReturn(Mono.just("openai/gpt-4o"));
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(promptService.stream(chatId, userId, new ChatRequest("hello", Set.of(), Set.of(), null), authentication))
                .expectNext("hello")
                .verifyComplete();

        assertThat(requestedModel()).isEqualTo("openai/gpt-4o");
    }

    @Test
    void stream_withNoModelSelectedForTheChat_streamsWithTheDefault() {
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(promptService.stream(chatId, userId, new ChatRequest("hello", Set.of(), Set.of(), null), authentication))
                .expectNext("hello")
                .verifyComplete();

        assertThat(requestedModel()).isEqualTo("qwen3-8b");
        verify(chatModelSelection).get(chatId);
    }

    /**
     * A selection is a convenience, not a requirement: a turn whose selection cannot be read still
     * gets an answer, from the default model.
     */
    @Test
    void stream_whenTheSelectionCannotBeRead_streamsWithTheDefault() {
        when(chatModelSelection.get(chatId)).thenReturn(Mono.error(new IllegalStateException("redis down")));
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(promptService.stream(chatId, userId, new ChatRequest("hello", Set.of(), Set.of(), null), authentication))
                .expectNext("hello")
                .verifyComplete();

        assertThat(requestedModel()).isEqualTo("qwen3-8b");
    }

    @Test
    void stream_withASlashCommand_handsTheRouterTheChatsModel() {
        McpSchema.Tool mcpTool = mock(McpSchema.Tool.class);
        when(mcpTool.name()).thenReturn("search");
        when(mcpTool.description()).thenReturn("Search tool");
        ToolSlashCommand toolCommand = new ToolSlashCommand(mcpTool);

        when(chatModelSelection.get(chatId)).thenReturn(Mono.just("openai/gpt-4o"));
        when(slashCommandService.commands(Set.of("search"))).thenReturn(List.of(toolCommand));
        when(slashCommandRouter.route(eq(toolCommand), eq(chatId), eq(userId), anyString(),
                any(), any(), anyString(), eq(LLM_API_KEY))).thenReturn(Flux.just("tool-result"));

        StepVerifier.create(promptService.stream(chatId, userId,
                        new ChatRequest("search for cats", Set.of("search"), Set.of(), null), authentication))
                .expectNext("tool-result")
                .verifyComplete();

        verify(slashCommandRouter).route(eq(toolCommand), eq(chatId), eq(userId), eq("search for cats"),
                any(AttachmentResolution.class), any(), eq("openai/gpt-4o"), eq(LLM_API_KEY));
    }

    private void stubBasicPromptChain(Flux<String> emissions) {
        stubBasicPromptResponses(chatResponsesOf(emissions));
    }

    private void stubBasicPromptResponses(Flux<ChatResponse> chatResponses) {
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        lenient().when(mcpIdentityProvider.getToolCallbacks(ArgumentMatchers.anySet())).thenReturn(List.of());
        lenient().when(localToolRegistry.callback(ImageGenerationTool.GENERATE_IMAGE)).thenReturn(imageToolCallback);
        lenient().when(localToolRegistry.callback(VideoGenerationTool.GENERATE_VIDEO)).thenReturn(videoToolCallback);
        lenient().when(localToolRegistry.callback(com.solesonic.tools.ExpertsTool.ASK_EXPERTS)).thenReturn(expertsToolCallback);
        lenient().when(localToolRegistry.callback(com.solesonic.tools.ScheduledActionTools.SCHEDULE_ACTION)).thenReturn(scheduleToolCallback);
        lenient().when(localToolRegistry.callback(com.solesonic.tools.ScheduledActionTools.LIST_SCHEDULED_ACTIONS)).thenReturn(scheduleListToolCallback);
        lenient().when(localToolRegistry.callback(com.solesonic.tools.ScheduledActionTools.DELETE_SCHEDULED_ACTION)).thenReturn(scheduleDeleteToolCallback);
        when(requestSpec.tools(ArgumentMatchers.any())).thenReturn(requestSpec);
        lenient().when(requestSpec.messages(ArgumentMatchers.<Message>any())).thenReturn(requestSpec);
        lenient().when(requestSpec.advisors(ArgumentMatchers.<Consumer<ChatClient.AdvisorSpec>>any()))
                .thenReturn(requestSpec);
        lenient().when(requestSpec.advisors(ArgumentMatchers.<Advisor>any())).thenReturn(requestSpec);
        when(requestSpec.toolContext(any())).thenReturn(requestSpec);
        when(requestSpec.options(any())).thenReturn(requestSpec);
        when(requestSpec.stream()).thenReturn(streamResponseSpec);
        when(streamResponseSpec.chatResponse()).thenReturn(chatResponses);
    }

    private static ToolCallback webTool(String name) {
        ToolCallback toolCallback = mock(ToolCallback.class);
        lenient().when(toolCallback.getToolDefinition())
                .thenReturn(ToolDefinition.builder().name(name).description(name).inputSchema("{}").build());
        return toolCallback;
    }

    /**
     * The tools as offered, with each web tool's undated-result wrapper taken off.
     */
    private static List<ToolCallback> unwrapped(List<ToolCallback> toolCallbacks) {
        return toolCallbacks.stream()
                .map(toolCallback -> switch (toolCallback) {
                    case UndatedWebResultToolCallback undated -> undated.delegate();
                    case PipelineRunToolCallback pipelineRun -> pipelineRun.delegate();
                    default -> toolCallback;
                })
                .toList();
    }

    private static Flux<ChatResponse> chatResponsesOf(Flux<String> emissions) {
        return emissions.map(text -> new ChatResponse(List.of(new Generation(new AssistantMessage(text)))));
    }

    /**
     * A turn the server reported on, in the shape a llama.cpp-style server closes one with: the
     * answer and the finish reason on one response, the counts on it too. The model name is
     * deliberately not the one the call requested — recording what actually answered is the whole
     * reason {@code responseMetadata.model} exists separately from the configured model.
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

    private void resolvesToImage(String fileName, String visionDescription) {
        ChatAttachmentDescription attachmentDescription =
                new ChatAttachmentDescription(UUID.randomUUID(), fileName, null, visionDescription);

        List<ChatAttachmentDescription> descriptions = List.of(attachmentDescription);

        when(attachmentContextResolver.resolve(any(), any(), any(), any(), any())).thenReturn(
                new AttachmentResolution(descriptions, AttachmentContextFormatter.context(descriptions)));
    }

    /**
     * The token is taken before any attachment work, so a principal that cannot supply one fails
     * ahead of several seconds of vision and embedding calls rather than behind them.
     */
    @Test
    void stream_withNonJwtPrincipal_throwsBeforeResolvingAttachments() {
        when(authentication.getPrincipal()).thenReturn("not-a-jwt");
        ChatRequest chatRequest = new ChatRequest("hello", Set.of(), Set.of(), null);

        assertThatThrownBy(() -> promptService.stream(chatId, userId, chatRequest, authentication).blockFirst())
                .isInstanceOf(IllegalStateException.class);

        verifyNoInteractions(attachmentContextResolver);
    }

    /**
     * A user without a key fails before any attachment is read, so they are not made to wait through
     * vision and indexing calls that could only have been made on someone else's key.
     */
    @Test
    void stream_forAUserWithNoKey_throwsBeforeResolvingAttachments() {
        when(userLlmKeyService.requireKey(userId)).thenThrow(new LlmKeyMissingException());
        ChatRequest chatRequest = new ChatRequest("hello", Set.of(), Set.of(), null);

        assertThatThrownBy(() -> promptService.stream(chatId, userId, chatRequest, authentication).blockFirst())
                .isInstanceOf(LlmKeyMissingException.class);

        verifyNoInteractions(attachmentContextResolver, chatClient, slashCommandRouter);
    }

    /**
     * Vision and document indexing are blocking calls made inside the resolver, so they see the
     * user's key through the scope.
     */
    @Test
    void stream_resolvesAttachmentsOnTheUsersKey() {
        List<Optional<LlmApiKey>> keysSeen = new ArrayList<>();

        when(attachmentContextResolver.resolve(any(), any(), any(), any(), any())).thenAnswer(_ -> {
            keysSeen.add(LlmCredentialScope.userKey());
            return new AttachmentResolution(List.of(), null);
        });
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(promptService.stream(chatId, userId, new ChatRequest("hello", Set.of(), Set.of(), null), authentication))
                .expectNext("hello")
                .verifyComplete();

        assertThat(keysSeen).containsExactly(Optional.of(LLM_API_KEY));
    }

    /**
     * A streamed call runs on the SDK's dispatcher, out of reach of the scope, so the key travels on
     * the call itself.
     */
    @Test
    void stream_sendsTheUsersKeyOnTheStreamedCallAndToRetrieval() {
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(promptService.stream(chatId, userId, new ChatRequest("hello", Set.of(), Set.of(), null), authentication))
                .expectNext("hello")
                .verifyComplete();

        ArgumentCaptor<OpenAiChatOptions.Builder> optionsCaptor = ArgumentCaptor.captor();
        verify(requestSpec).options(optionsCaptor.capture());

        assertThat(optionsCaptor.getValue().build().getCustomHeaders())
                .containsEntry("Authorization", "Bearer sk-user-0000000001");
        verify(vectorStoreService).retrievalAugmentationAdvisor(userId, chatId, LLM_API_KEY);
    }

    @Test
    void stream_withNoCommandsAndStickyAgentPresent_delegatesToA2AAgent() {
        ChatRequest chatRequest = new ChatRequest("what is the weather?", Set.of(), Set.of(), null);
        when(a2aStickyAgentService.getActiveAgent(chatId))
                .thenReturn(Mono.just(Optional.of("weather-agent")));
        when(a2aAgentService.delegate(eq(chatId), eq("weather-agent"), anyString(), any(), any(), any()))
                .thenReturn(Flux.just("forecast"));

        StepVerifier.create(promptService.stream(chatId, userId, chatRequest, authentication))
                .expectNext("forecast")
                .verifyComplete();

        verify(a2aAgentService).delegate(eq(chatId), eq("weather-agent"), eq("what is the weather?"), any(), any(), any());
        verifyNoInteractions(slashCommandRouter);

        //A remote agent has no token accounting to report, so this turn must leave the column null
        //rather than write an empty record over it.
        verifyNoInteractions(chatMessageService);
    }

    /**
     * The whole point of the column: what the server said answered, which a router or fallback group
     * can make a different model from the one the call asked for.
     */
    @Test
    void stream_withNoCommandsAndNoStickyAgent_persistsWhatTheServerReportedForTheTurn() {
        ChatRequest chatRequest = new ChatRequest("hello", Set.of(), Set.of(), null);
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));

        AdvisorCaptureFeed advisorCaptureFeed = new AdvisorCaptureFeed();
        stubBasicPromptResponses(advisorCaptureFeed.feeding(reportedTurn("hi there")));
        advisorCaptureFeed.readAdvisorParamsOf(requestSpec);

        StepVerifier.create(promptService.stream(chatId, userId, chatRequest, authentication))
                .expectNext("hi there")
                .verifyComplete();

        ArgumentCaptor<ResponseMetadata> metadataCaptor = ArgumentCaptor.captor();

        verify(chatMessageService).updateResponseMetadata(eq(chatId), any(ZonedDateTime.class),
                metadataCaptor.capture(), anyList());

        ResponseMetadata responseMetadata = metadataCaptor.getValue();

        assertThat(responseMetadata.model()).isEqualTo(SERVER_REPORTED_MODEL);
        assertThat(responseMetadata.model()).isNotEqualTo("qwen3-8b");
        assertThat(responseMetadata.totalTokens()).isEqualTo(340);
        assertThat(responseMetadata.modelCalls()).isEqualTo(1);
    }

    @Test
    void stream_withNoCommandsAndNoStickyAgent_routesToBasicPrompt() {
        ChatRequest chatRequest = new ChatRequest("hello", Set.of(), Set.of(), null);
        when(a2aStickyAgentService.getActiveAgent(chatId))
                .thenReturn(Mono.just(Optional.empty()));
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(promptService.stream(chatId, userId, chatRequest, authentication))
                .expectNext("hello")
                .verifyComplete();

        //The basic prompt is a classpath template, not an MCP fetch — the MCP round trip that used to
        //happen here is gone, and a regression that reinstated it would cost every turn a call.
        verify(requestSpec).system(anyString());
        verifyNoInteractions(slashCommandRouter);
    }

    /**
     * The routing decision is all this class makes for a slash command: the command, the user's own
     * words and the resolved attachments go to the router untouched.
     */
    @Test
    void stream_withASlashCommand_handsItToTheRouterWithTheUsersOwnWords() {
        McpSchema.Tool mcpTool = mock(McpSchema.Tool.class);
        when(mcpTool.name()).thenReturn("search");
        when(mcpTool.description()).thenReturn("Search tool");
        ToolSlashCommand toolCommand = new ToolSlashCommand(mcpTool);

        ChatRequest chatRequest = new ChatRequest("search for cats", Set.of("search"), Set.of(), null);

        when(slashCommandService.commands(Set.of("search"))).thenReturn(List.of(toolCommand));
        when(slashCommandRouter.route(eq(toolCommand), eq(chatId), eq(userId), anyString(),
                any(), any(), anyString(), eq(LLM_API_KEY))).thenReturn(Flux.just("tool-result"));

        StepVerifier.create(promptService.stream(chatId, userId, chatRequest, authentication))
                .expectNext("tool-result")
                .verifyComplete();

        verify(slashCommandRouter).route(eq(toolCommand), eq(chatId), eq(userId), eq("search for cats"),
                any(AttachmentResolution.class), any(), eq("qwen3-8b"), eq(LLM_API_KEY));

        //A slash command never reaches the sticky-agent lookup: the router owns that bookkeeping.
        verify(a2aStickyAgentService, never()).getActiveAgent(any());
    }

    /**
     * The tool context every route is handed carries the user's own token and both ids — the MCP
     * tools called mid-turn have no other way to act as the user, and the image interceptor cannot
     * store a generated image without them.
     */
    @Test
    void stream_buildsTheToolContextFromTheRequestsOwnTokenAndIds() {
        ChatRequest chatRequest = new ChatRequest("hello", Set.of(), Set.of(), null);
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(promptService.stream(chatId, userId, chatRequest, authentication))
                .expectNext("hello")
                .verifyComplete();

        ArgumentCaptor<Map<String, Object>> contextCaptor = ArgumentCaptor.captor();
        verify(requestSpec).toolContext(contextCaptor.capture());

        assertThat(contextCaptor.getValue())
                .containsEntry("userToken", "token-abc")
                .containsEntry("userId", userId)
                .containsEntry(PromptService.CHAT_ID, chatId)
                .containsEntry(PromptService.PROGRESS_TOKEN, chatId)
                .containsEntry(PromptService.REFERENCE_ATTACHMENT_IDS, Set.of());
    }

    /**
     * The model may decide to make an image itself. The tool is the local one; an MCP tool of the same
     * name is never offered alongside it.
     */
    @Test
    void stream_offersTheModelTheLocalGenerateImageTool() {
        ToolCallback webSearch = webTool("web_search");
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        stubBasicPromptChain(Flux.just("hello"));
        when(mcpIdentityProvider.getToolCallbacks(ArgumentMatchers.anySet())).thenReturn(List.of(webSearch));

        StepVerifier.create(promptService.stream(chatId, userId, new ChatRequest("hello", Set.of(), Set.of(), null), authentication))
                .expectNext("hello")
                .verifyComplete();

        ArgumentCaptor<Set<String>> toolNamesCaptor = ArgumentCaptor.captor();
        verify(mcpIdentityProvider).getToolCallbacks(toolNamesCaptor.capture());

        assertThat(toolNamesCaptor.getValue())
                .contains("web_search")
                .doesNotContain(ImageGenerationTool.GENERATE_IMAGE);

        ArgumentCaptor<List<ToolCallback>> toolsCaptor = ArgumentCaptor.captor();
        verify(requestSpec).tools(toolsCaptor.capture());

        assertThat(unwrapped(toolsCaptor.getValue())).isEqualTo(List.of(webSearch, imageToolCallback, videoToolCallback, expertsToolCallback,
                scheduleToolCallback, scheduleListToolCallback, scheduleDeleteToolCallback));
    }

    /**
     * The send's image attachment ids ride in the tool context, never in the prompt, so the image
     * tool can be handed the bytes without the model ever seeing them.
     */
    @Test
    void stream_putsTheSendsImageIdsInTheToolContext() {
        UUID imageId = UUID.randomUUID();
        ChatRequest chatRequest = new ChatRequest("make it a watercolor", Set.of(), Set.of(imageId), null);
        when(attachmentContextResolver.resolve(any(), any(), any(), any(), any()))
                .thenReturn(new AttachmentResolution(List.of(), null, Set.of(imageId)));
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        stubBasicPromptChain(Flux.just("done"));

        StepVerifier.create(promptService.stream(chatId, userId, chatRequest, authentication))
                .expectNext("done")
                .verifyComplete();

        ArgumentCaptor<Map<String, Object>> contextCaptor = ArgumentCaptor.captor();
        verify(requestSpec).toolContext(contextCaptor.capture());

        assertThat(contextCaptor.getValue())
                .containsEntry(PromptService.REFERENCE_ATTACHMENT_IDS, Set.of(imageId));
    }

    /**
     * The image block travels as its own message, and the user message keeps the user's own words.
     * Folding the block into the user message is what let the retrieval advisor bury it: that
     * advisor rewrites the last user message into "here is retrieved context, answer from it and no
     * prior knowledge", and an image description inside that wrapper loses to the documents.
     */
    @Test
    void stream_withAttachments_sendsTheImageContextAsItsOwnMessage() {
        UUID attachmentId = UUID.randomUUID();
        ChatRequest chatRequest = new ChatRequest("what is this?", Set.of(), Set.of(attachmentId), null);

        resolvesToImage("screenshot.png", "a login screen");
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        stubBasicPromptChain(Flux.just("that is a login screen"));

        StepVerifier.create(promptService.stream(chatId, userId, chatRequest, authentication))
                .expectNext("that is a login screen")
                .verifyComplete();

        verify(attachmentContextResolver).resolve(chatId, userId, "what is this?", Set.of(attachmentId), DECIDE);
        verify(requestSpec).user("what is this?");

        ArgumentCaptor<Message> messageCaptor = ArgumentCaptor.forClass(Message.class);
        verify(requestSpec).messages(messageCaptor.capture());

        Message imageContextMessage = messageCaptor.getValue();

        assertThat(imageContextMessage.getText())
                .contains("screenshot.png")
                .contains("a login screen");

        //A user message, not a system one: MessageChatMemoryAdvisor hoists system messages to the
        //front of the prompt, which would strand this behind the whole conversation history.
        assertThat(imageContextMessage).isInstanceOf(UserMessage.class);

        //The system prompt is rendered from a classpath template, so the description block reaches the
        //model only as its own message -- never folded into the user's words.
        verify(requestSpec).system(anyString());
    }

    @Test
    void stream_withoutAttachments_addsNoImageContextMessage() {
        ChatRequest chatRequest = new ChatRequest("plain question", Set.of(), Set.of(), null);

        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        stubBasicPromptChain(Flux.just("an answer"));

        StepVerifier.create(promptService.stream(chatId, userId, chatRequest, authentication))
                .expectNext("an answer")
                .verifyComplete();

        verify(requestSpec).user("plain question");
        verify(requestSpec, never()).messages(ArgumentMatchers.<Message>any());
    }

    /**
     * The sticky-agent route has no message structure to put a separate block into — a remote agent
     * takes a single string — so the described images are inlined ahead of the user's words.
     */
    @Test
    void stream_withStickyAgentAndAttachments_inlinesTheImageBlock() {
        UUID attachmentId = UUID.randomUUID();
        ChatRequest chatRequest = new ChatRequest("what is this?", Set.of(), Set.of(attachmentId), null);

        resolvesToImage("sky.png", "an overcast sky");
        when(a2aStickyAgentService.getActiveAgent(chatId))
                .thenReturn(Mono.just(Optional.of("weather-agent")));
        when(a2aAgentService.delegate(eq(chatId), eq("weather-agent"), anyString(), any(), any(), any()))
                .thenReturn(Flux.just("forecast"));

        StepVerifier.create(promptService.stream(chatId, userId, chatRequest, authentication))
                .expectNext("forecast")
                .verifyComplete();

        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        verify(a2aAgentService).delegate(eq(chatId), eq("weather-agent"), messageCaptor.capture(), any(), any(), any());

        assertThat(messageCaptor.getValue())
                .contains("sky.png")
                .endsWith("what is this?");
    }

    /**
     * A command that resolves to nothing must fail rather than silently fall through to the default
     * LLM path answering a question the user did not ask.
     */
    @Test
    void stream_withAnUnresolvableCommand_throwsIllegalState() {
        ChatRequest chatRequest = new ChatRequest("do the thing", Set.of("/unknown"), Set.of(), null);
        when(slashCommandService.commands(Set.of("/unknown"))).thenReturn(List.of());

        assertThatThrownBy(() -> promptService.stream(chatId, userId, chatRequest, authentication).blockFirst())
                .isInstanceOf(IllegalStateException.class);

        verifyNoInteractions(attachmentContextResolver);
    }

    /**
     * {@code /generate_image} sends the attached images themselves as references, so describing them
     * first would be a vision call nobody reads.
     */
    @Test
    void stream_withALocalToolCommand_resolvesImagesAsReferencesOnly() {
        UUID imageId = UUID.randomUUID();
        LocalToolSlashCommand generateImage = new LocalToolSlashCommand(
                ImageGenerationTool.GENERATE_IMAGE, ImageGenerationTool.GENERATE_IMAGE, "Generates an image");
        ChatRequest chatRequest = new ChatRequest("make it a watercolor",
                Set.of(ImageGenerationTool.GENERATE_IMAGE), Set.of(imageId), null);

        when(slashCommandService.commands(Set.of(ImageGenerationTool.GENERATE_IMAGE))).thenReturn(List.of(generateImage));
        when(slashCommandRouter.route(eq(generateImage), eq(chatId), eq(userId), anyString(),
                any(), any(), anyString(), eq(LLM_API_KEY))).thenReturn(Flux.just("done"));

        StepVerifier.create(promptService.stream(chatId, userId, chatRequest, authentication))
                .expectNext("done")
                .verifyComplete();

        verify(attachmentContextResolver).resolve(chatId, userId, "make it a watercolor", Set.of(imageId), REFERENCE_ONLY);
    }

    /**
     * Tool routes get no image prose by design, so an MCP tool command never pays for it either.
     */
    @Test
    void stream_withAnMcpToolCommand_resolvesImagesAsReferencesOnly() {
        UUID imageId = UUID.randomUUID();
        McpSchema.Tool mcpTool = mock(McpSchema.Tool.class);
        when(mcpTool.name()).thenReturn("search");
        when(mcpTool.description()).thenReturn("Search tool");
        ToolSlashCommand toolCommand = new ToolSlashCommand(mcpTool);
        ChatRequest chatRequest = new ChatRequest("search for this", Set.of("search"), Set.of(imageId), null);

        when(slashCommandService.commands(Set.of("search"))).thenReturn(List.of(toolCommand));
        when(slashCommandRouter.route(eq(toolCommand), eq(chatId), eq(userId), anyString(),
                any(), any(), anyString(), eq(LLM_API_KEY))).thenReturn(Flux.just("tool-result"));

        StepVerifier.create(promptService.stream(chatId, userId, chatRequest, authentication))
                .expectNext("tool-result")
                .verifyComplete();

        verify(attachmentContextResolver).resolve(chatId, userId, "search for this", Set.of(imageId), REFERENCE_ONLY);
    }

    /**
     * A remote agent takes a single string, so the only way it learns what an image shows is the
     * description inlined into that string.
     */
    @Test
    void stream_withAnAgentCommand_describesImages() {
        UUID imageId = UUID.randomUUID();
        AgentSlashCommand agentCommand = new AgentSlashCommand("weather-agent", "weather-agent", "Weather");
        ChatRequest chatRequest = new ChatRequest("what is this?", Set.of("weather-agent"), Set.of(imageId), null);

        when(slashCommandService.commands(Set.of("weather-agent"))).thenReturn(List.of(agentCommand));
        when(slashCommandRouter.route(eq(agentCommand), eq(chatId), eq(userId), anyString(),
                any(), any(), anyString(), eq(LLM_API_KEY))).thenReturn(Flux.just("forecast"));

        StepVerifier.create(promptService.stream(chatId, userId, chatRequest, authentication))
                .expectNext("forecast")
                .verifyComplete();

        verify(attachmentContextResolver).resolve(chatId, userId, "what is this?", Set.of(imageId), DESCRIBE);
    }

    /**
     * A pinned conversation goes to a remote agent, which cannot call a local tool, so its images are
     * still described up front.
     */
    @Test
    void stream_withAStickyAgent_describesImages() {
        UUID imageId = UUID.randomUUID();
        ChatRequest chatRequest = new ChatRequest("what is this?", Set.of(), Set.of(imageId), null);

        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.of("weather-agent")));
        when(a2aAgentService.delegate(eq(chatId), eq("weather-agent"), anyString(), any(), any(), any())).thenReturn(Flux.just("forecast"));

        StepVerifier.create(promptService.stream(chatId, userId, chatRequest, authentication))
                .expectNext("forecast")
                .verifyComplete();

        verify(attachmentContextResolver).resolve(chatId, userId, "what is this?", Set.of(imageId), DESCRIBE);
    }

    /**
     * Plain chat hands the decision to the resolver, with the user's own words for the decision model
     * to read. The chat model is only ever offered generate_image for the images, never a way to look.
     */
    @Test
    void stream_onPlainChat_decidesFromTheUsersWordsAndOffersOnlyGenerateImage() {
        UUID imageId = UUID.randomUUID();
        ChatRequest chatRequest = new ChatRequest("create a picture of this person relaxing on a beach", Set.of(), Set.of(imageId), null);
        stubBasicPromptChain(Flux.just("done"));

        StepVerifier.create(promptService.stream(chatId, userId, chatRequest, authentication))
                .expectNext("done")
                .verifyComplete();

        verify(attachmentContextResolver).resolve(chatId, userId, "create a picture of this person relaxing on a beach",
                Set.of(imageId), DECIDE);

        ArgumentCaptor<Object> toolsCaptor = ArgumentCaptor.captor();
        verify(requestSpec).tools(toolsCaptor.capture());
        assertThat(toolsCaptor.getValue()).isEqualTo(List.of(imageToolCallback, videoToolCallback, expertsToolCallback,
                scheduleToolCallback, scheduleListToolCallback, scheduleDeleteToolCallback));
    }

    @Test
    void streamShared_aToolCommandSentWithoutTextIsNotHandedAnEmptyString() {
        LocalToolSlashCommand generateImage = new LocalToolSlashCommand(
                ImageGenerationTool.GENERATE_IMAGE, ImageGenerationTool.GENERATE_IMAGE, "Generates an image");
        when(slashCommandService.commands(Set.of(ImageGenerationTool.GENERATE_IMAGE))).thenReturn(List.of(generateImage));
        when(slashCommandRouter.routeShared(eq(generateImage), eq(chatId), eq(userId), eq("(sent without any text)"), any(),
                any(), anyString(), eq(LLM_API_KEY), eq(SHARED_SETTINGS.conversation().tools()))).thenReturn(Flux.just("drawn"));

        StepVerifier.create(promptService.streamShared(chatId, userId, SENDER_NAME, PARTICIPANTS,
                        new ChatRequest("  ", Set.of(ImageGenerationTool.GENERATE_IMAGE), Set.of(), null), authentication))
                .expectNext("drawn")
                .verifyComplete();
    }

    private PromptService promptServiceWithHandoffs() {
        PromptService service = new PromptService(chatClient, slashCommandService, slashCommandRouter, attachmentContextResolver,
                a2aAgentService, a2aStickyAgentService, chatModelSelection, vectorStoreService, userPreferencesService,
                mcpIdentityProvider, pipelineRunProgressService, chatMessageService, userMemoryService, new LiteLlmHeaderRegistry(Clock.systemUTC()),
                userLlmKeyService, localToolRegistry, chatDocumentHealer, SHARED_SETTINGS,
                expertsHint, mediaClaimCheck, nbaAgentRoute, jiraRoute, a2aHandoffService, model3dRoute, githubRoute, googleAccess, "qwen3-8b", Duration.ofMinutes(30));

        ReflectionTestUtils.setField(service, "agentName", "Izzy");
        ReflectionTestUtils.setField(service, "defaultSystemPromptResource", new ClassPathResource("prompts/basic-system-prompt.st"));
        ReflectionTestUtils.setField(service, "sharedSystemPromptResource", new ClassPathResource("prompts/shared-conversation-system.st"));

        return service;
    }

    /**
     * A plain Jira request goes to the orchestrator, which may hand it over (solesonic/handoff) to the jira agent
     * (solesonic/intent), and never reaches the chat model.
     */
    @Test
    void stream_aJiraRequestGoesToTheOrchestratorWithTheJiraIntent() {
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        when(jiraRoute.applies("Make a story for the login timeout")).thenReturn(true);
        when(jiraRoute.orchestratorName()).thenReturn("experts");
        when(jiraRoute.agentName()).thenReturn("jira");
        when(a2aAgentService.delegate(eq(chatId), eq("experts"), anyString(), any(), any(), any()))
                .thenReturn(Flux.just("Handing over"));

        StepVerifier.create(promptService.stream(chatId, userId,
                        new ChatRequest("Make a story for the login timeout", Set.of(), Set.of(), null), authentication))
                .expectNext("Handing over")
                .verifyComplete();

        verify(a2aAgentService).delegate(eq(chatId), eq("experts"), eq("Make a story for the login timeout"), eq("token-abc"),
                eq(Map.of("solesonic/handoff", true, "solesonic/intent", "jira")), any());
        verify(nbaAgentRoute, never()).applies(anyString());
        verifyNoInteractions(chatClient);
    }

    private String systemPromptFor(String message) {
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        stubBasicPromptChain(Flux.just("hello"));

        StepVerifier.create(promptService.stream(chatId, userId, new ChatRequest(message, Set.of(), Set.of(), null), authentication))
                .expectNext("hello")
                .verifyComplete();

        ArgumentCaptor<String> system = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).system(system.capture());

        return system.getValue();
    }

    /**
     * A message the decision model rates as needing experts ends with the hint for the model call: the system prompt
     * keeps the plain rule.
     */
    @Test
    void stream_endsTheMessageWithTheHintWhenTheDecisionModelRatesItAsNeedingExperts() {
        when(expertsHint.applies("Who won the Celtics game last night?")).thenReturn(true);

        assertThat(systemPromptFor("Who won the Celtics game last night?"))
                .contains("call ask_experts with a question that stands on its own")
                .doesNotContain(ExpertsHint.LINE);

        verify(requestSpec).advisors(ArgumentMatchers.<Advisor>argThat(advisor -> advisor instanceof TrailingUserNoteAdvisor));
    }

    @Test
    void stream_addsNoHintWhenTheMessageDoesNotNeedThem() {
        when(expertsHint.applies("Write a haiku about autumn")).thenReturn(false);

        assertThat(systemPromptFor("Write a haiku about autumn"))
                .contains("call ask_experts")
                .doesNotContain(ExpertsHint.LINE);

        verify(requestSpec, never()).advisors(ArgumentMatchers.<Advisor>argThat(advisor -> advisor instanceof TrailingUserNoteAdvisor));
    }

    @Test
    void stream_aTurnThatAsksForAnImageIsWatchedForAFalseClaim() {
        when(mediaClaimCheck.asksForMedia(chatId, "Give it tinted windows")).thenReturn(true);

        systemPromptFor("Give it tinted windows");

        verify(requestSpec).advisors(ArgumentMatchers.<Advisor>argThat(advisor -> advisor instanceof MediaClaimAdvisor));
    }

    @Test
    void stream_anyOtherTurnIsStreamedAsItComes() {
        systemPromptFor("Write a haiku about autumn");

        verify(requestSpec, never()).advisors(ArgumentMatchers.<Advisor>argThat(advisor -> advisor instanceof MediaClaimAdvisor));
    }

    /**
     * A plain message asking for current NBA standings goes to the NBA agent, unpinned, and never reaches the chat model.
     */
    @Test
    void stream_aCurrentNbaQuestionGoesToTheNbaAgent() {
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        when(nbaAgentRoute.applies("Tell me the NBA standings")).thenReturn(true);
        when(a2aAgentService.delegate(eq(chatId), eq("nba"), anyString(), any())).thenReturn(Flux.just("standings"));

        StepVerifier.create(promptService.stream(chatId, userId,
                        new ChatRequest("Tell me the NBA standings", Set.of(), Set.of(), null), authentication))
                .expectNext("standings")
                .verifyComplete();

        verify(a2aAgentService).delegate(chatId, "nba", "Tell me the NBA standings", "token-abc");
        verify(a2aStickyAgentService, never()).activate(any(), any());
        verifyNoInteractions(chatClient);
    }

    @Test
    void stream_offersTheCalendarOnlyToAUserWhoGrantedIt() {
        ToolCallback calendarTool = mock(ToolCallback.class);
        when(googleAccess.calendar(userId)).thenReturn(true);
        stubBasicPromptChain(Flux.just("Two meetings"));
        com.solesonic.tools.GoogleCalendarTools.NAMES.forEach(name -> when(localToolRegistry.callback(name)).thenReturn(calendarTool));
        lenient().when(jiraRoute.applies(anyString())).thenReturn(true);

        StepVerifier.create(promptService.stream(chatId, userId,
                        new ChatRequest("What's on my calendar today?", Set.of(), Set.of(), null), authentication))
                .expectNext("Two meetings")
                .verifyComplete();

        ArgumentCaptor<List<ToolCallback>> tools = ArgumentCaptor.captor();
        verify(requestSpec).tools(tools.capture());
        assertThat(tools.getValue()).filteredOn(calendarTool::equals).hasSize(4);
        com.solesonic.tools.GoogleTasksTools.NAMES.forEach(name -> verify(localToolRegistry, never()).callback(name));
        assertThat(systemPromptSent()).contains("Look up an event or task before", "You can't use the user's Google Tasks in this turn");
    }

    /** The chat model has the schedule tools, so a reminder goes to it even from a chat pinned to an agent. */
    @Test
    void stream_aReminderStaysWithTheChatModelWhateverItIsAbout() {
        lenient().when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.of("jira")));
        lenient().when(jiraRoute.applies(anyString())).thenReturn(true);
        lenient().when(githubRoute.applies(anyString())).thenReturn(true);
        lenient().when(nbaAgentRoute.applies(anyString())).thenReturn(true);
        stubBasicPromptChain(Flux.just("Done"));

        StepVerifier.create(promptService.stream(chatId, userId,
                        new ChatRequest("Remind me to close the Jira ticket tomorrow", Set.of(), Set.of(), null), authentication))
                .expectNext("Done")
                .verifyComplete();

        verify(a2aAgentService, never()).delegate(any(), anyString(), anyString(), any());
        assertThat(systemPromptSent()).contains("Call schedule_action when the user's own message asks for it");
    }

    @Test
    void stream_anyOtherMessageTakesTheDefaultRoute() {
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        when(nbaAgentRoute.applies("Who has the most NBA titles?")).thenReturn(false);
        stubBasicPromptChain(Flux.just("Celtics"));

        StepVerifier.create(promptService.stream(chatId, userId,
                        new ChatRequest("Who has the most NBA titles?", Set.of(), Set.of(), null), authentication))
                .expectNext("Celtics")
                .verifyComplete();

        verify(a2aAgentService, never()).delegate(any(), anyString(), anyString(), any());
    }

    /**
     * A chat pinned to an agent stays with it: the decision model isn't asked.
     */
    @Test
    void stream_aPinnedChatIsNeverRoutedToTheNbaAgent() {
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.of("weather-agent")));
        when(a2aAgentService.delegate(eq(chatId), eq("weather-agent"), anyString(), any(), any(), any())).thenReturn(Flux.just("forecast"));

        StepVerifier.create(promptService.stream(chatId, userId,
                        new ChatRequest("Tell me the NBA standings", Set.of(), Set.of(), null), authentication))
                .expectNext("forecast")
                .verifyComplete();

        verify(nbaAgentRoute, never()).applies(anyString());
    }

    private static final UUID FILE_ID = UUID.fromString("20000000-0000-0000-0000-000000000001");

    private static final Map<String, Object> FILES = Map.of("solesonic/attachments", List.of(Map.of(
            "id", FILE_ID.toString(), "fileName", "trace.log", "contentType", "text/plain", "sizeBytes", 2048L)));

    private void theChatsLatestFileIsALog() {
        when(chatMessageService.latestAttachments(chatId, userId)).thenReturn(List.of(new ChatAttachmentSummary(FILE_ID,
                UUID.randomUUID(), "trace.log", null, "text/plain", 2048, false, null, true, null)));
    }

    /** The message itself has no files: the latest ones in the chat are what it means ("Which issue?" "IB-42"). */
    @Test
    void stream_aChatPinnedToTheJiraAgentSendsItTheLatestFiles() {
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.of("jira")));
        when(jiraRoute.agentName()).thenReturn("jira");
        theChatsLatestFileIsALog();
        when(a2aAgentService.delegate(eq(chatId), eq("jira"), anyString(), any(), any(), any())).thenReturn(Flux.just("Attach?"));

        StepVerifier.create(promptService.stream(chatId, userId,
                        new ChatRequest("IB-42", Set.of(), Set.of(), null), authentication))
                .expectNext("Attach?")
                .verifyComplete();

        verify(a2aAgentService).delegate(eq(chatId), eq("jira"), eq("IB-42"), eq("token-abc"), eq(FILES), any());
    }

    @Test
    void stream_aChatPinnedToTheJiraAgentSendsItTheWholeConversation() {
        List<Map<String, String>> conversation = List.of(Map.of("role", "assistant", "text", "Created IB-217"));
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.of("jira")));
        when(jiraRoute.agentName()).thenReturn("jira");
        when(chatMessageService.conversationSoFar(chatId)).thenReturn(conversation);
        when(a2aAgentService.delegate(eq(chatId), eq("jira"), anyString(), any(), any(), any())).thenReturn(Flux.just("Assign?"));

        StepVerifier.create(promptService.stream(chatId, userId,
                        new ChatRequest("assign it to me", Set.of(), Set.of(), null), authentication))
                .expectNext("Assign?")
                .verifyComplete();

        verify(a2aAgentService).delegate(eq(chatId), eq("jira"), eq("assign it to me"), eq("token-abc"),
                eq(Map.of("solesonic/conversation", conversation)), any());
    }

    @Test
    void stream_aChatPinnedToAnotherAgentSendsNoFiles() {
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.of("news")));
        when(jiraRoute.agentName()).thenReturn("jira");
        when(a2aAgentService.delegate(eq(chatId), eq("news"), anyString(), any(), any(), any())).thenReturn(Flux.just("ok"));

        StepVerifier.create(promptService.stream(chatId, userId,
                        new ChatRequest("hello", Set.of(), Set.of(), null), authentication))
                .expectNext("ok")
                .verifyComplete();

        verify(a2aAgentService).delegate(eq(chatId), eq("news"), anyString(), any(), eq(Map.of()), any());
        verify(chatMessageService, never()).latestAttachments(any(), any());
        verify(chatMessageService, never()).conversationSoFar(any());
    }

    /** The first message of a Jira conversation: the files go with the transfer, not to the orchestrator. */
    @Test
    @SuppressWarnings("unchecked")
    void stream_aJiraRequestsFilesGoToTheJiraAgentAndNotTheOrchestrator() {
        com.solesonic.config.a2a.A2AAgentRegistry registry = org.mockito.Mockito.mock(com.solesonic.config.a2a.A2AAgentRegistry.class);
        when(registry.agent("jira")).thenReturn(Optional.of(
                org.mockito.Mockito.mock(com.solesonic.model.a2a.RegisteredAgent.class)));
        a2aHandoffService = new A2AHandoffService(a2aAgentService, a2aStickyAgentService, registry,
                Set.of("jira"), "experts", model3dOrderService, "model3d");
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        when(a2aStickyAgentService.activate(chatId, "jira")).thenReturn(Mono.empty());
        when(jiraRoute.applies(anyString())).thenReturn(true);
        when(jiraRoute.orchestratorName()).thenReturn("experts");
        when(jiraRoute.agentName()).thenReturn("jira");
        theChatsLatestFileIsALog();
        when(a2aAgentService.delegate(eq(chatId), eq("experts"), anyString(), any(), any(), any())).thenAnswer(call -> {
            ((java.util.function.Consumer<com.solesonic.model.a2a.A2AHandoff>) call.getArgument(5)).accept(
                    new com.solesonic.model.a2a.A2AHandoff("transfer", "jira", "Add this to IB-42", null));
            return Flux.just("");
        });
        when(a2aAgentService.delegate(eq(chatId), eq("jira"), anyString(), any(), any(), any())).thenReturn(Flux.just("Attach?"));

        StepVerifier.create(promptServiceWithHandoffs().stream(chatId, userId,
                        new ChatRequest("Add this to IB-42", Set.of(), Set.of(FILE_ID), null), authentication))
                .expectNext("", "Attach?")
                .verifyComplete();

        verify(a2aAgentService).delegate(eq(chatId), eq("experts"), anyString(), any(),
                eq(Map.of("solesonic/handoff", true, "solesonic/intent", "jira")), any());
        verify(a2aAgentService).delegate(eq(chatId), eq("jira"), eq("Add this to IB-42"), any(), eq(FILES), any());
    }

    /** The chat is pinned to the 3D printing expert, which gets the picture's id and what was said. */
    @Test
    void stream_aRequestToMakeSomethingWithA3dPrinterGoesToItsExpert() {
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        when(a2aStickyAgentService.activate(chatId, "model3d")).thenReturn(Mono.empty());
        when(model3dRoute.applies(chatId, userId, "I want to build an stl", Set.of())).thenReturn(true);
        theChatsLatestFileIsALog();
        when(a2aAgentService.delegate(eq(chatId), eq("model3d"), anyString(), any(), any(), any())).thenReturn(Flux.just("What for?"));

        StepVerifier.create(promptService.stream(chatId, userId,
                        new ChatRequest("I want to build an stl", Set.of(), Set.of(), null), authentication))
                .expectNext("What for?")
                .verifyComplete();

        verify(a2aStickyAgentService).activate(chatId, "model3d");
        verify(a2aAgentService).delegate(eq(chatId), eq("model3d"), eq("I want to build an stl"), eq("token-abc"), eq(FILES), any());
        verifyNoInteractions(chatClient);
    }

    /** A model file sent without a word: the expert hears so, and which models it can have changed. */
    @Test
    @SuppressWarnings("unchecked")
    void stream_the3dExpertIsToldWhichModelsItCanChange() {
        UUID modelId = UUID.randomUUID();
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        when(a2aStickyAgentService.activate(chatId, "model3d")).thenReturn(Mono.empty());
        when(model3dRoute.applies(chatId, userId, "", Set.of(FILE_ID))).thenReturn(true);
        when(model3dRoute.models(chatId, userId)).thenReturn(List.of(
                new Model3dRoute.Model(modelId, false, "A wrist rest", "sculpt", List.of(80.0, 40.0, 20.0)),
                new Model3dRoute.Model(FILE_ID, true, "clip.stl", null, null)));
        when(a2aAgentService.delegate(eq(chatId), eq("model3d"), anyString(), any(), any(), any())).thenReturn(Flux.just("What should change?"));

        StepVerifier.create(promptService.stream(chatId, userId, new ChatRequest("", Set.of(), Set.of(FILE_ID), null), authentication))
                .expectNext("What should change?")
                .verifyComplete();

        verify(a2aAgentService).delegate(eq(chatId), eq("model3d"), eq("(sent without any text)"), any(), eq(Map.of("solesonic/models", List.of(
                Map.of("id", modelId.toString(), "uploaded", false, "description", "A wrist rest", "kind", "sculpt", "dimensionsMm", List.of(80.0, 40.0, 20.0)),
                Map.of("id", FILE_ID.toString(), "uploaded", true, "description", "clip.stl")))), any());
    }

    /** Its command takes the same way, so what it orders on the first message is made. */
    @Test
    @SuppressWarnings("unchecked")
    void stream_aModelOrderedOnThe3dExpertsCommandIsStarted() {
        AgentSlashCommand command = new AgentSlashCommand("model3d", "model3d", "3D printing expert");
        com.solesonic.model.a2a.A2AModel3dOrder order = new com.solesonic.model.a2a.A2AModel3dOrder(
                Map.of("kind", "part", "pieces", List.of(Map.of("name", "Cube", "prompt", "A 20 mm cube"))), List.of(), null);
        when(slashCommandService.commands(Set.of("model3d"))).thenReturn(List.of(command));
        when(a2aStickyAgentService.activate(chatId, "model3d")).thenReturn(Mono.empty());
        when(a2aStickyAgentService.deactivate(chatId)).thenReturn(Mono.empty());
        when(a2aStickyAgentService.deactivateTask(chatId)).thenReturn(Mono.empty());
        when(a2aAgentService.delegate(eq(chatId), eq("model3d"), anyString(), any(), any(), any())).thenAnswer(call -> {
            ((java.util.function.Consumer<com.solesonic.model.a2a.A2AHandoff>) call.getArgument(5)).accept(
                    new com.solesonic.model.a2a.A2AHandoff("generate_3d_model", null, null, null, order));
            return Flux.empty();
        });
        when(model3dOrderService.start(chatId, userId, order)).thenReturn(
                new com.solesonic.service.model3d.Model3dOrderService.Result(true, "Started"));

        StepVerifier.create(promptService.stream(chatId, userId,
                        new ChatRequest("a 20 mm cube", Set.of("model3d"), Set.of(), null), authentication))
                .expectNext("Started")
                .verifyComplete();

        verifyNoInteractions(slashCommandRouter);
    }

    /** The chat is pinned to the GitHub agent, which gets what was said, and no other route is asked. */
    @Test
    void stream_aGithubRequestPinsTheChatToItsAgentAndSendsTheConversation() {
        List<Map<String, String>> conversation = List.of(Map.of("role", "user", "text", "I work on octo/app"));
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        when(a2aStickyAgentService.activate(chatId, "github")).thenReturn(Mono.empty());
        when(githubRoute.applies("merge #12")).thenReturn(true);
        when(chatMessageService.conversationSoFar(chatId)).thenReturn(conversation);
        when(a2aAgentService.delegate(eq(chatId), eq("github"), anyString(), any(), any(), any())).thenReturn(Flux.just("Merge it?"));

        StepVerifier.create(promptService.stream(chatId, userId,
                        new ChatRequest("merge #12", Set.of(), Set.of(), null), authentication))
                .expectNext("Merge it?")
                .verifyComplete();

        verify(a2aStickyAgentService).activate(chatId, "github");
        verify(a2aAgentService).delegate(eq(chatId), eq("github"), eq("merge #12"), eq("token-abc"),
                eq(Map.of("solesonic/conversation", conversation)), any());
        verify(model3dRoute, never()).applies(any(), any(), any(), any());
        verify(nbaAgentRoute, never()).applies(anyString());
        verifyNoInteractions(chatClient);
    }

    @Test
    void stream_aChatPinnedToTheGithubAgentSendsItTheConversationWithoutAskingAgain() {
        List<Map<String, String>> conversation = List.of(Map.of("role", "assistant", "text", "Which repository?"));
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.of("github")));
        when(chatMessageService.conversationSoFar(chatId)).thenReturn(conversation);
        when(a2aAgentService.delegate(eq(chatId), eq("github"), anyString(), any(), any(), any())).thenReturn(Flux.just("Merge it?"));

        StepVerifier.create(promptService.stream(chatId, userId,
                        new ChatRequest("octo/app", Set.of(), Set.of(), null), authentication))
                .expectNext("Merge it?")
                .verifyComplete();

        verify(a2aAgentService).delegate(eq(chatId), eq("github"), eq("octo/app"), eq("token-abc"),
                eq(Map.of("solesonic/conversation", conversation)), any());
        verify(githubRoute, never()).applies(any());
    }

    @Test
    void stream_aJiraRequestIsNotAskedAboutGithub() {
        when(a2aStickyAgentService.getActiveAgent(chatId)).thenReturn(Mono.just(Optional.empty()));
        when(jiraRoute.applies(anyString())).thenReturn(true);
        when(jiraRoute.orchestratorName()).thenReturn("experts");
        when(jiraRoute.agentName()).thenReturn("jira");
        when(a2aAgentService.delegate(eq(chatId), eq("experts"), anyString(), any(), any(), any())).thenReturn(Flux.just("ok"));

        StepVerifier.create(promptService.stream(chatId, userId,
                        new ChatRequest("merge #12 and close IB-4", Set.of(), Set.of(), null), authentication))
                .expectNext("ok")
                .verifyComplete();

        verify(githubRoute, never()).applies(any());
    }
}
