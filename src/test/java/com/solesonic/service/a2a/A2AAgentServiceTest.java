package com.solesonic.service.a2a;

import com.solesonic.model.a2a.A2AParticipantMessage;
import com.solesonic.config.a2a.A2ATracePropagationInterceptor;
import com.solesonic.config.JacksonConfig;
import com.solesonic.config.a2a.A2AAgentRegistry;
import com.solesonic.config.a2a.A2AClientProperties;
import com.solesonic.exception.a2a.A2AAgentUnavailableException;
import com.solesonic.model.a2a.A2AElicitationExtension;
import com.solesonic.model.a2a.A2ASound;
import com.solesonic.model.a2a.A2ASoundExtension;
import com.solesonic.model.chat.ElicitationEvent;
import com.solesonic.model.chat.SoundCue;
import com.solesonic.model.chat.history.ChatMessage;
import com.solesonic.service.chat.ChatMessageService;
import com.solesonic.service.chat.PendingMessageMetadata;
import com.solesonic.service.chat.events.ElicitationService;
import com.solesonic.service.chat.events.NotificationService;
import io.modelcontextprotocol.spec.McpSchema;
import org.a2aproject.sdk.client.MessageEvent;
import org.a2aproject.sdk.client.TaskEvent;
import org.a2aproject.sdk.client.TaskUpdateEvent;
import org.a2aproject.sdk.spec.Artifact;
import org.a2aproject.sdk.spec.DataPart;
import org.a2aproject.sdk.spec.FilePart;
import org.a2aproject.sdk.spec.FileWithBytes;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.Task;
import org.a2aproject.sdk.spec.TaskArtifactUpdateEvent;
import org.a2aproject.sdk.spec.TaskState;
import org.a2aproject.sdk.spec.TaskStatus;
import org.a2aproject.sdk.spec.TaskStatusUpdateEvent;
import org.a2aproject.sdk.spec.TextPart;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.util.unit.DataSize;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;
import reactor.test.publisher.PublisherProbe;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class A2AAgentServiceTest {

    private static final UUID CHAT_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final String AGENT = "network";
    private static final UUID ELICITATION_ID = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final Duration AGENT_TIMEOUT = Duration.ofSeconds(5);
    private static final DataSize MAX_SOUND = DataSize.ofKilobytes(1);
    private static final byte[] CLIP = "ID3-fake-mp3".getBytes(StandardCharsets.UTF_8);
    private static final SoundCue CUE = new SoundCue("sound-1", "a".repeat(64), "theme", true,
            new SoundCue.PartSource("url", "/izzybot/sounds/" + "a".repeat(64), "audio/mpeg"));

    @Mock
    private A2AAgentRegistry agentRegistry;

    @Mock
    private NotificationService notificationService;

    @Mock
    private com.solesonic.repository.chat.ChatRepository chatRepository;

    @Mock
    private com.solesonic.service.user.UserPreferencesService userPreferencesService;

    @Mock
    private OpenTasks openTasks;

    @Mock
    private ChatMessageService chatMessageService;

    @Mock
    private ElicitationService elicitationService;

    @Mock
    private A2ASoundService soundService;

    private final com.solesonic.service.chat.events.ActivityCards activityCards = org.mockito.Mockito.mock();

    private final PendingMessageMetadata pendingMessageMetadata = new PendingMessageMetadata();

    private final JsonMapper jsonMapper = new JacksonConfig().jsonMapper();

    private A2AAgentService agentService;

    @BeforeEach
    void setUp() {
        A2AClientProperties properties = new A2AClientProperties(false, AGENT_TIMEOUT.toSeconds(),
                new A2AClientProperties.Litellm("http://litellm:4000", "sk-izzybot"),
                new A2AClientProperties.Sound(MAX_SOUND, Duration.ofDays(7)));

        agentService = new A2AAgentService(agentRegistry, notificationService, openTasks, chatMessageService, elicitationService, jsonMapper, properties,
                soundService, pendingMessageMetadata, chatRepository, userPreferencesService,
                new A2ATracePropagationInterceptor(io.micrometer.tracing.Tracer.NOOP, io.micrometer.tracing.propagation.Propagator.NOOP),
                new com.solesonic.identity.AgentIdentityService(null, "off"),
                org.mockito.Mockito.mock(com.solesonic.service.memory.ExpertMemories.class), activityCards);
    }

    private static Artifact soundArtifact() {
        return Artifact.builder()
                .artifactId("sound-1")
                .name("sound")
                .parts(new FilePart(new FileWithBytes("audio/mpeg", "theme.mp3", CLIP)))
                .metadata(Map.of(A2ASoundExtension.METADATA_KEY, Map.of("cue", "theme", "playOnce", true)))
                .build();
    }

    @SuppressWarnings("all")
    private static TaskUpdateEvent sound(String taskId) {
        return update(new TaskArtifactUpdateEvent(taskId, soundArtifact(), "context-1", false, true, null));
    }

    /**
     * Drives one turn the way {@code delegate} does, without an SDK client: disposing the turn's sink
     * disposes the turn.
     */
    private Flux<String> turnOf(Consumer<A2AAgentService.DelegatedTurn> script) {
        return Flux.create(sink -> {
            A2AAgentService.DelegatedTurn turn = agentService.turn(CHAT_ID, AGENT, sink);
            sink.onDispose(turn::dispose);
            script.accept(turn);
        });
    }

    private static Task task(String taskId, TaskState state, List<Artifact> artifacts) {
        return Task.builder()
                .id(taskId)
                .contextId("context-1")
                .status(new TaskStatus(state))
                .artifacts(artifacts)
                .build();
    }

    private static Artifact artifact(String text) {
        return Artifact.builder()
                .artifactId("artifact-1")
                .parts(new TextPart(text))
                .build();
    }

    private static Message agentMessage(String text) {
        return Message.builder()
                .role(Message.Role.ROLE_AGENT)
                .parts(new TextPart(text))
                .messageId("message-1")
                .build();
    }

    private static Map<String, Object> requestedSchema() {
        return Map.of("type", "object", "properties", Map.of("choice", Map.of("type", "string")));
    }

    private static Message promptMessage() {
        return Message.builder()
                .role(Message.Role.ROLE_AGENT)
                .messageId("prompt-1")
                .parts(new DataPart(Map.of("elicitation", Map.of(
                        "mode", "form",
                        "message", "Alex, play or pass?",
                        "requestedSchema", requestedSchema(),
                        "_meta", Map.of("feud/prompt", "play_or_pass")))))
                .build();
    }

    private static TaskUpdateEvent update(TaskArtifactUpdateEvent artifactEvent) {
        return new TaskUpdateEvent(task(artifactEvent.taskId(), TaskState.TASK_STATE_WORKING, null), artifactEvent);
    }

    private static TaskUpdateEvent update(TaskStatusUpdateEvent statusEvent) {
        return new TaskUpdateEvent(task(statusEvent.taskId(), TaskState.TASK_STATE_WORKING, null), statusEvent);
    }

    private static TaskUpdateEvent text(String taskId, String text) {
        return update(new TaskArtifactUpdateEvent(taskId, artifact(text), "context-1", false, true, null));
    }

    private static TaskUpdateEvent status(String taskId, TaskState state) {
        return update(new TaskStatusUpdateEvent(taskId, new TaskStatus(state), "context-1", null));
    }

    @SuppressWarnings("all")
    private static TaskUpdateEvent prompt(String taskId) {
        return update(new TaskStatusUpdateEvent(taskId,
                new TaskStatus(TaskState.TASK_STATE_INPUT_REQUIRED, promptMessage(), null), "context-1", null));
    }

    private List<String> savedReplies() {
        ArgumentCaptor<ChatMessage> saved = ArgumentCaptor.forClass(ChatMessage.class);
        verify(chatMessageService, atLeastOnce()).save(saved.capture());

        assertThat(saved.getAllValues()).allSatisfy(chatMessage -> {
            assertThat(chatMessage.getChatId()).isEqualTo(CHAT_ID);
            assertThat(chatMessage.getMessageType()).isEqualTo(MessageType.ASSISTANT);
        });

        return saved.getAllValues().stream().map(ChatMessage::getMessage).toList();
    }

    private void promptIsRaised(Mono<McpSchema.ElicitResult> answer) {
        when(openTasks.open(CHAT_ID, AGENT, "task-3")).thenReturn(Mono.empty());
        when(elicitationService.prepareElicitation(CHAT_ID)).thenReturn(new ElicitationService.ElicitationHandle(ELICITATION_ID));
        when(elicitationService.awaitResultAsync(CHAT_ID, ELICITATION_ID)).thenReturn(answer);
    }

    /**
     * An open task outlives the registry: a chat that waits on an agent that is gone after a restart is told why, once, instead of
     * failing every message.
     */
    @Test
    void theTaskOfAnUnknownAgentIsClosedAndTheTurnFailsWithAMessageForTheUser() {
        when(agentRegistry.agent("network")).thenReturn(Optional.empty());
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());

        StepVerifier.create(agentService.delegate(CHAT_ID, "network", "and yesterday?"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOf(A2AAgentUnavailableException.class)
                        .hasMessage("The network agent is not available right now. Send your message again to continue without it."))
                .verify();

        verify(openTasks).close(CHAT_ID, AGENT);
    }

    @Test
    void anUnknownAgentStillFailsWithTheUsersMessageWhenItsTaskCannotBeClosed() {
        when(agentRegistry.agent("network")).thenReturn(Optional.empty());
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.error(new IllegalStateException("redis down")));

        StepVerifier.create(agentService.delegate(CHAT_ID, "network", "and yesterday?"))
                .expectError(A2AAgentUnavailableException.class)
                .verify();
    }

    /** An interview's question in plain words: it is shown, and the task waits for the answer. */
    @Test
    void aQuestionInPlainWordsIsShownAndKeepsTheTaskOpen() {
        when(openTasks.open(CHAT_ID, AGENT, "task-1")).thenReturn(Mono.empty());

        StepVerifier.create(turnOf(turn -> agentService.handleEvent(turn, update(new TaskStatusUpdateEvent("task-1",
                        new TaskStatus(TaskState.TASK_STATE_INPUT_REQUIRED, agentMessage("Who is it for?"), null), "context-1", null)))))
                .expectNext("Who is it for?")
                .verifyComplete();

        assertThat(savedReply().getMessage()).isEqualTo("Who is it for?");
        verify(openTasks).open(CHAT_ID, AGENT, "task-1");
    }

    /** The message was about something else: the task was open before, and stays so without a new day to live. */
    @Test
    void aMessageHandedBackLeavesTheOpenTaskAsItWas() {
        Artifact release = Artifact.builder().artifactId("handoff").name("handoff")
                .parts(List.of(new DataPart(Map.of("handoff", Map.of("action", "release"))))).build();

        StepVerifier.create(turnOf(turn -> {
                    agentService.handleEvent(turn, update(new TaskArtifactUpdateEvent("task-1", release, "context-1", false, true, null)));
                    agentService.handleEvent(turn, status("task-1", TaskState.TASK_STATE_INPUT_REQUIRED));
                }))
                .verifyComplete();

        verifyNoInteractions(openTasks);
    }

    @Test
    void nothingIsReleasedUntilTheTurnIsSubscribed() {
        Flux<String> turn = agentService.delegate(CHAT_ID, "network", "and yesterday?");

        assertThat(turn).isNotNull();
        verifyNoInteractions(agentRegistry, openTasks);
    }

    @Test
    void everyFirstMessageAsksForTheElicitationAndSoundExtensions() {
        Message continuing = agentService.firstMessage(CHAT_ID, "play", "task-1");
        Message starting = agentService.firstMessage(CHAT_ID, "new game Alex vs Sam", null);

        assertThat(continuing.extensions()).containsExactly(A2AElicitationExtension.URI, A2ASoundExtension.URI, com.solesonic.model.a2a.A2AActivityExtension.URI);
        assertThat(continuing.taskId()).isEqualTo("task-1");
        assertThat(continuing.contextId()).isEqualTo(CHAT_ID.toString());
        assertThat(starting.extensions()).containsExactly(A2AElicitationExtension.URI, A2ASoundExtension.URI, com.solesonic.model.a2a.A2AActivityExtension.URI);
        assertThat(starting.taskId()).isNull();
    }

    /**
     * The cue is pending before the reply's first chunk can arrive, and never waits on Redis: the
     * store here never completes, yet the cue is already there.
     */
    @Test
    void aSoundIsCuedForTheReplyAndNeverShownOrSavedAsText() {
        Sinks.Empty<Void> store = Sinks.empty();
        AtomicReference<Map<String, Object>> pendingBeforeReply = new AtomicReference<>();
        when(soundService.cue(any())).thenReturn(CUE);
        when(soundService.store(eq(CUE.soundId()), any())).thenReturn(store.asMono());
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());

        StepVerifier.create(turnOf(turn -> {
                    agentService.handleEvent(turn, sound("task-1"));
                    pendingBeforeReply.set(pendingMessageMetadata.take(CHAT_ID));
                    agentService.handleEvent(turn, text("task-1", "Welcome to Family Feud!"));
                    agentService.handleEvent(turn, status("task-1", TaskState.TASK_STATE_COMPLETED));
                }))
                .expectNext("Welcome to Family Feud!")
                .verifyComplete();

        assertThat(pendingBeforeReply.get()).containsEntry(A2ASoundExtension.METADATA_KEY, CUE);
        assertThat(savedReplies()).containsExactly("Welcome to Family Feud!");
        assertThat(store.currentSubscriberCount()).isEqualTo(1);

        ArgumentCaptor<A2ASound> cued = ArgumentCaptor.forClass(A2ASound.class);
        verify(soundService).cue(cued.capture());
        assertThat(cued.getValue().cueId()).isEqualTo("sound-1");
        assertThat(cued.getValue().bytes()).isEqualTo(CLIP);
    }

    @Test
    void aSoundRepeatedInTheTaskSnapshotIsCuedOnce() {
        when(soundService.cue(any())).thenReturn(CUE);
        when(soundService.store(any(), any())).thenReturn(Mono.empty());
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());

        StepVerifier.create(turnOf(turn -> {
                    agentService.handleEvent(turn, sound("task-1"));
                    agentService.handleEvent(turn, text("task-1", "Welcome!"));
                    agentService.handleEvent(turn, new TaskEvent(task("task-1", TaskState.TASK_STATE_COMPLETED,
                            List.of(soundArtifact(), artifact("Welcome!")))));
                }))
                .expectNext("Welcome!")
                .verifyComplete();

        verify(soundService).cue(any());
        verify(soundService).store(any(), any());
    }

    @Test
    void aSoundOnlyInTheTaskSnapshotIsCued() {
        when(soundService.cue(any())).thenReturn(CUE);
        when(soundService.store(any(), any())).thenReturn(Mono.empty());
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());

        StepVerifier.create(turnOf(turn -> agentService.handleEvent(turn, new TaskEvent(task("task-1",
                        TaskState.TASK_STATE_COMPLETED, List.of(soundArtifact(), artifact("Welcome!")))))))
                .expectNext("Welcome!")
                .verifyComplete();

        assertThat(pendingMessageMetadata.take(CHAT_ID)).containsEntry(A2ASoundExtension.METADATA_KEY, CUE);
        assertThat(savedReplies()).containsExactly("Welcome!");
    }

    @Test
    void onlyTheTurnsFirstSoundIsCuedOrStored() {
        when(soundService.cue(any())).thenReturn(CUE);
        when(soundService.store(any(), any())).thenReturn(Mono.empty());
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());
        Artifact second = Artifact.builder(soundArtifact()).artifactId("sound-2").build();

        StepVerifier.create(turnOf(turn -> {
                    agentService.handleEvent(turn, sound("task-1"));
                    agentService.handleEvent(turn, update(new TaskArtifactUpdateEvent("task-1", second, "context-1", false, true, null)));
                    agentService.handleEvent(turn, text("task-1", "Welcome!"));
                    agentService.handleEvent(turn, status("task-1", TaskState.TASK_STATE_COMPLETED));
                }))
                .expectNext("Welcome!")
                .verifyComplete();

        verify(soundService).cue(any());
        verify(soundService).store(any(), any());
    }

    @Test
    void aSoundAfterTheReplyHasStartedIsNeitherCuedNorStored() {
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());

        StepVerifier.create(turnOf(turn -> {
                    agentService.handleEvent(turn, text("task-1", "Welcome!"));
                    agentService.handleEvent(turn, sound("task-1"));
                    agentService.handleEvent(turn, status("task-1", TaskState.TASK_STATE_COMPLETED));
                }))
                .expectNext("Welcome!")
                .verifyComplete();

        verifyNoInteractions(soundService);
        assertThat(pendingMessageMetadata.take(CHAT_ID)).isEmpty();
    }

    @Test
    void aSoundThatCannotBeStoredDoesNotFailTheTurn() {
        when(soundService.cue(any())).thenReturn(CUE);
        when(soundService.store(any(), any())).thenReturn(Mono.error(new IllegalStateException("redis down")));
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());

        StepVerifier.create(turnOf(turn -> {
                    agentService.handleEvent(turn, sound("task-1"));
                    agentService.handleEvent(turn, text("task-1", "Welcome!"));
                    agentService.handleEvent(turn, status("task-1", TaskState.TASK_STATE_COMPLETED));
                }))
                .expectNext("Welcome!")
                .verifyComplete();
    }

    @Test
    void anAudioFileOverTheLimitIsNeitherCuedNorShown() {
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());
        Artifact oversized = Artifact.builder()
                .artifactId("sound-2")
                .name("sound")
                .parts(new FilePart(new FileWithBytes("audio/mpeg", "theme.mp3", new byte[(int) MAX_SOUND.toBytes() + 1])))
                .build();

        StepVerifier.create(turnOf(turn -> {
                    agentService.handleEvent(turn, update(new TaskArtifactUpdateEvent("task-1", oversized, "context-1", false, true, null)));
                    agentService.handleEvent(turn, status("task-1", TaskState.TASK_STATE_COMPLETED));
                }))
                .verifyComplete();

        verifyNoInteractions(soundService);
        assertThat(pendingMessageMetadata.take(CHAT_ID)).isEmpty();
    }

    @Test
    void aCompletedReplyIsSavedToHistoryAsOneAssistantMessage() {
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());

        StepVerifier.create(turnOf(turn -> {
                    agentService.handleEvent(turn, update(new TaskStatusUpdateEvent("task-1",
                            new TaskStatus(TaskState.TASK_STATE_WORKING, agentMessage("Running query_sql…"), null), "context-1", null)));
                    agentService.handleEvent(turn, text("task-1", "Two devices "));
                    agentService.handleEvent(turn, text("task-1", "are offline."));
                    agentService.handleEvent(turn, status("task-1", TaskState.TASK_STATE_COMPLETED));
                }))
                .expectNext("", "Two devices ", "are offline.")
                .verifyComplete();

        assertThat(savedReplies()).containsExactly("Two devices are offline.");
    }

    /* As it arrives over JSON-RPC from a protobuf Struct: every number a double. */
    private static Map<String, Object> reportedCalls() {
        return Map.of("solesonic/responseMetadata", Map.of("calls", List.of(
                Map.of("model", "small", "completionTokens", 12.0, "tokensPerSecond", 80.5,
                        "liteLlm", Map.of("modelName", "qwen3.5-9b-uncensored")),
                Map.of("model", "large", "promptTokens", 812.0, "completionTokens", 240.0, "totalTokens", 1052.0,
                        "tokensPerSecond", 40.6,
                        "liteLlm", Map.of("modelName", "qwen4-35b-a3b", "responseDurationMillis", 6120.5)))));
    }

    private ChatMessage savedReply() {
        ArgumentCaptor<ChatMessage> saved = ArgumentCaptor.forClass(ChatMessage.class);
        verify(chatMessageService).save(saved.capture());
        return saved.getValue();
    }

    @Test
    void theModelCallsAnAgentReportsOnItsFinalStatusAreSavedWithTheReply() {
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());

        StepVerifier.create(turnOf(turn -> {
                    agentService.handleEvent(turn, text("task-1", "Boston leads the East."));
                    agentService.handleEvent(turn, update(new TaskStatusUpdateEvent("task-1",
                            new TaskStatus(TaskState.TASK_STATE_COMPLETED), "context-1", reportedCalls())));
                }))
                .expectNext("Boston leads the East.")
                .verifyComplete();

        ChatMessage reply = savedReply();
        assertThat(reply.getResponseMetadata()).isNotNull();
        assertThat(reply.getResponseMetadata().model()).isEqualTo("large");
        assertThat(reply.getResponseMetadata().routedModel()).isEqualTo("qwen4-35b-a3b");
        assertThat(reply.getResponseMetadata().tokensPerSecond()).isEqualTo(40.6);
        assertThat(reply.getResponseMetadata().modelCalls()).isEqualTo(2);
        assertThat(reply.getResponseMetadata().completionTokens()).isEqualTo(252);
        assertThat(reply.getResponseMetadataCalls()).hasSize(2);
    }

    @Test
    void theModelCallsOnAFinishedTaskSnapshotAreSavedWithTheReply() {
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());
        Task finished = Task.builder()
                .id("task-1")
                .contextId("context-1")
                .status(new TaskStatus(TaskState.TASK_STATE_COMPLETED))
                .artifacts(List.of(artifact("final")))
                .metadata(reportedCalls())
                .build();

        StepVerifier.create(turnOf(turn -> agentService.handleEvent(turn, new TaskEvent(finished))))
                .expectNext("final")
                .verifyComplete();

        assertThat(savedReply().getResponseMetadata().routedModel()).isEqualTo("qwen4-35b-a3b");
    }

    @Test
    void aReplyWhoseAgentReportedNothingReadableIsSavedWithoutAccounting() {
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());
        Map<String, Object> unreadable = Map.of("solesonic/responseMetadata", Map.of("calls", "not a list"));

        StepVerifier.create(turnOf(turn -> {
                    agentService.handleEvent(turn, text("task-1", "An answer."));
                    agentService.handleEvent(turn, update(new TaskStatusUpdateEvent("task-1",
                            new TaskStatus(TaskState.TASK_STATE_COMPLETED), "context-1", unreadable)));
                }))
                .expectNext("An answer.")
                .verifyComplete();

        ChatMessage reply = savedReply();
        assertThat(reply.getMessage()).isEqualTo("An answer.");
        assertThat(reply.getResponseMetadata()).isNull();
        assertThat(reply.getResponseMetadataCalls()).isNull();
    }

    @Test
    void aFailedReplyIsNotSaved() {
        StepVerifier.create(turnOf(turn -> {
                    agentService.handleEvent(turn, text("task-1", "partial"));
                    agentService.handleEvent(turn, status("task-1", TaskState.TASK_STATE_FAILED));
                }))
                .expectNext("partial")
                .expectError(IllegalStateException.class)
                .verify();

        verifyNoInteractions(chatMessageService);
        //The agent still has the conversation, so the answer to its last question goes back to it.
        verifyNoInteractions(openTasks);
    }

    @Test
    void aReplyOfProgressOnlyIsNotSaved() {
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());

        StepVerifier.create(turnOf(turn -> {
                    agentService.handleEvent(turn, update(new TaskStatusUpdateEvent("task-1",
                            new TaskStatus(TaskState.TASK_STATE_WORKING, agentMessage("Running query_sql…"), null), "context-1", null)));
                    agentService.handleEvent(turn, status("task-1", TaskState.TASK_STATE_COMPLETED));
                }))
                .expectNext("")
                .verifyComplete();

        verifyNoInteractions(chatMessageService);
    }

    /**
     * A working status is progress, not answer text: it goes to the notification side channel and only
     * an empty chunk reaches the turn.
     */
    @Test
    void workingStatusBecomesAProgressNotificationNotAnswerText() {
        Message progress = agentMessage("Running query_sql…");

        StepVerifier.create(turnOf(turn -> {
                    agentService.handleEvent(turn, update(new TaskStatusUpdateEvent(
                            "task-1", new TaskStatus(TaskState.TASK_STATE_WORKING, progress, null), "context-1", null)));
                    turn.finish();
                }))
                .expectNext("")
                .verifyComplete();

        verify(notificationService).emitProgress(CHAT_ID, progress);
    }

    @Test
    void messageEventEmitsItsTextParts() {
        StepVerifier.create(turnOf(turn -> agentService.handleEvent(turn, new MessageEvent(agentMessage("response chunk")))))
                .expectNext("response chunk")
                .verifyComplete();

        assertThat(savedReplies()).containsExactly("response chunk");
    }

    @Test
    void terminalTaskEventEmitsItsArtifactsClearsTheTaskAndCompletes() {
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());

        StepVerifier.create(turnOf(turn -> agentService.handleEvent(turn,
                        new TaskEvent(task("task-1", TaskState.TASK_STATE_COMPLETED, List.of(artifact("final")))))))
                .expectNext("final")
                .verifyComplete();

        verify(openTasks).close(CHAT_ID, AGENT);
    }

    @Test
    void inputRequiredTaskEventStoresTheTaskIdAndCompletes() {
        when(openTasks.open(CHAT_ID, AGENT, "task-1")).thenReturn(Mono.empty());

        StepVerifier.create(turnOf(turn -> agentService.handleEvent(turn,
                        new TaskEvent(task("task-1", TaskState.TASK_STATE_INPUT_REQUIRED,
                                List.of(artifact("What is the title?")))))))
                .expectNext("What is the title?")
                .verifyComplete();

        verify(openTasks).open(CHAT_ID, AGENT, "task-1");
        verifyNoInteractions(elicitationService);
    }

    @Test
    void inputRequiredStatusUpdateEmitsTheQuestionStoresTheTaskIdAndCompletes() {
        when(openTasks.open(CHAT_ID, AGENT, "task-2")).thenReturn(Mono.empty());

        StepVerifier.create(turnOf(turn -> agentService.handleEvent(turn, update(new TaskStatusUpdateEvent("task-2",
                        new TaskStatus(TaskState.TASK_STATE_INPUT_REQUIRED, agentMessage("What priority?"), null),
                        "context-1", null)))))
                .expectNext("What priority?")
                .verifyComplete();

        verify(openTasks).open(CHAT_ID, AGENT, "task-2");
        verifyNoInteractions(elicitationService);
    }

    /**
     * The reply before the prompt is saved before the prompt's own row, so history reads in the order
     * it happened, and the turn stays open for the answer.
     */
    @Test
    void aPromptIsRaisedAfterTheReplyBeforeItIsSavedAndTheTurnStaysOpen() {
        promptIsRaised(Mono.never());

        StepVerifier.create(turnOf(turn -> {
                    agentService.handleEvent(turn, text("task-3", "Face-off! "));
                    agentService.handleEvent(turn, prompt("task-3"));
                }))
                .expectNext("Face-off! ")
                .expectNoEvent(Duration.ofMillis(100))
                .thenCancel()
                .verify();

        ArgumentCaptor<ElicitationEvent> raised = ArgumentCaptor.forClass(ElicitationEvent.class);
        InOrder inOrder = inOrder(chatMessageService, elicitationService);
        inOrder.verify(chatMessageService).save(any(ChatMessage.class));
        inOrder.verify(elicitationService).emitElicitation(eq(CHAT_ID), eq(ELICITATION_ID), raised.capture());

        assertThat(raised.getValue()).isEqualTo(ElicitationEvent.form(CHAT_ID, ELICITATION_ID, "Alex, play or pass?",
                requestedSchema(), Map.of("feud/prompt", "play_or_pass")));
        assertThat(savedReplies()).containsExactly("Face-off!");
        verify(openTasks).open(CHAT_ID, AGENT, "task-3");
    }

    @Test
    void anAcceptedAnswerContinuesTheTaskAndItsReplyStreamsIntoTheSameTurn() {
        promptIsRaised(Mono.just(new McpSchema.ElicitResult(McpSchema.ElicitResult.Action.ACCEPT, Map.of("choice", "play"))));
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());

        List<Message> sent = new ArrayList<>();

        StepVerifier.create(turnOf(turn -> {
                    turn.start(outgoing -> {
                        sent.add(outgoing);

                        if (sent.size() == 2) {
                            agentService.handleEvent(turn, text("task-3", "Alex plays."));
                            agentService.handleEvent(turn, status("task-3", TaskState.TASK_STATE_COMPLETED));
                        }
                    }, agentService.firstMessage(CHAT_ID, "buzz", "task-3"));

                    agentService.handleEvent(turn, text("task-3", "Face-off! "));
                    agentService.handleEvent(turn, prompt("task-3"));
                }))
                .expectNext("Face-off! ", "Alex plays.")
                .verifyComplete();

        assertThat(sent).hasSize(2);
        Message answer = sent.get(1);
        assertThat(answer.taskId()).isEqualTo("task-3");
        assertThat(answer.contextId()).isEqualTo(CHAT_ID.toString());
        assertThat(answer.extensions()).containsExactly(A2AElicitationExtension.URI);
        assertThat(answer.parts()).singleElement().isInstanceOf(DataPart.class);

        JsonNode data = jsonMapper.valueToTree(((DataPart) answer.parts().getFirst()).data());
        assertThat(data).isEqualTo(jsonMapper.readTree(
                "{\"elicitationResponse\":{\"action\":\"accept\",\"content\":{\"choice\":\"play\"}}}"));

        assertThat(savedReplies()).containsExactly("Face-off!", "Alex plays.");
    }

    /**
     * The A2A client reports the first exchange's stream ending (when the answer is sent) as a null error. The turn
     * goes on: the reply to the answer streams into it and it finishes normally.
     */
    @Test
    void theFirstStreamEndingWhenTheAnswerIsSentDoesNotEndTheTurn() {
        promptIsRaised(Mono.just(new McpSchema.ElicitResult(McpSchema.ElicitResult.Action.ACCEPT, Map.of("decision", "approve"))));
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());

        List<Message> sent = new ArrayList<>();

        StepVerifier.create(turnOf(turn -> {
                    turn.start(outgoing -> {
                        sent.add(outgoing);

                        if (sent.size() == 2) {
                            agentService.streamError(turn, null);
                            agentService.handleEvent(turn, text("task-3", "Moved 5 issues to Cancelled"));
                            agentService.handleEvent(turn, status("task-3", TaskState.TASK_STATE_COMPLETED));
                        }
                    }, agentService.firstMessage(CHAT_ID, "close xero issues", "task-3"));

                    agentService.handleEvent(turn, prompt("task-3"));
                }))
                .expectNext("Moved 5 issues to Cancelled")
                .verifyComplete();

        assertThat(savedReplies()).containsExactly("Moved 5 issues to Cancelled");
    }

    @Test
    void aRealStreamErrorStillFailsTheTurn() {
        StepVerifier.create(turnOf(turn -> agentService.streamError(turn, new IllegalStateException("connection lost"))))
                .expectErrorMessage("connection lost")
                .verify();
    }

    /**
     * The continued task's snapshot carries the reply shown before the prompt as well as the new one;
     * the user sees each once.
     */
    @Test
    void aContinuedTasksSnapshotDoesNotShowTheReplyFromBeforeThePromptAgain() {
        promptIsRaised(Mono.just(new McpSchema.ElicitResult(McpSchema.ElicitResult.Action.ACCEPT, Map.of("choice", "play"))));
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());

        Artifact beforePrompt = Artifact.builder().artifactId("reply-1").parts(new TextPart("Face-off! ")).build();
        Artifact afterPrompt = Artifact.builder().artifactId("reply-2").parts(new TextPart("Alex plays.")).build();
        List<Message> sent = new ArrayList<>();

        StepVerifier.create(turnOf(turn -> {
                    turn.start(outgoing -> {
                        sent.add(outgoing);

                        if (sent.size() == 2) {
                            Task finished = task("task-3", TaskState.TASK_STATE_COMPLETED, List.of(beforePrompt, afterPrompt));
                            agentService.handleEvent(turn, new TaskEvent(finished));
                        }
                    }, agentService.firstMessage(CHAT_ID, "sunscreen", "task-3"));

                    agentService.handleEvent(turn, update(new TaskArtifactUpdateEvent("task-3", beforePrompt, "context-1", false, true, null)));
                    agentService.handleEvent(turn, prompt("task-3"));
                }))
                .expectNext("Face-off! ", "Alex plays.")
                .verifyComplete();

        assertThat(savedReplies()).containsExactly("Face-off!", "Alex plays.");
    }

    /**
     * An agent that keeps one artifact id for its reply replaces the earlier text; the new text is shown.
     */
    @Test
    void aReplyReplacedUnderTheSameArtifactIdIsShown() {
        promptIsRaised(Mono.just(new McpSchema.ElicitResult(McpSchema.ElicitResult.Action.ACCEPT, Map.of("choice", "play"))));
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());

        List<Message> sent = new ArrayList<>();

        StepVerifier.create(turnOf(turn -> {
                    turn.start(outgoing -> {
                        sent.add(outgoing);

                        if (sent.size() == 2) {
                            Task finished = task("task-3", TaskState.TASK_STATE_COMPLETED, List.of(artifact("Alex plays.")));
                            agentService.handleEvent(turn, new TaskEvent(finished));
                        }
                    }, agentService.firstMessage(CHAT_ID, "sunscreen", "task-3"));

                    agentService.handleEvent(turn, text("task-3", "Face-off! "));
                    agentService.handleEvent(turn, prompt("task-3"));
                }))
                .expectNext("Face-off! ", "Alex plays.")
                .verifyComplete();
    }

    /**
     * Nothing is sent: the task stays open, so the user's next typed message continues it.
     */
    @Test
    void aDeclinedPromptEndsTheTurnAndSendsNothing() {
        promptIsRaised(Mono.just(new McpSchema.ElicitResult(McpSchema.ElicitResult.Action.DECLINE, null)));

        List<Message> sent = new ArrayList<>();

        StepVerifier.create(turnOf(turn -> {
                    turn.start(sent::add, agentService.firstMessage(CHAT_ID, "buzz", "task-3"));
                    agentService.handleEvent(turn, prompt("task-3"));
                }))
                .verifyComplete();

        assertThat(sent).hasSize(1);
        verify(openTasks).open(CHAT_ID, AGENT, "task-3");
        verify(openTasks, never()).close(any(), anyString());
    }

    @Test
    void anAcceptedAnswerWithNothingToForwardEndsTheTurn() {
        promptIsRaised(Mono.just(new McpSchema.ElicitResult(McpSchema.ElicitResult.Action.ACCEPT, null)));

        List<Message> sent = new ArrayList<>();

        StepVerifier.create(turnOf(turn -> {
                    turn.start(sent::add, agentService.firstMessage(CHAT_ID, "buzz", "task-3"));
                    agentService.handleEvent(turn, prompt("task-3"));
                }))
                .verifyComplete();

        assertThat(sent).hasSize(1);
    }

    @Test
    void anAnswerThatCannotBeSentFailsTheTurn() {
        promptIsRaised(Mono.just(new McpSchema.ElicitResult(McpSchema.ElicitResult.Action.ACCEPT, Map.of("choice", "play"))));

        List<Message> sent = new ArrayList<>();

        StepVerifier.create(turnOf(turn -> {
                    turn.start(outgoing -> {
                        sent.add(outgoing);

                        if (sent.size() == 2) {
                            throw new IllegalStateException("connection refused");
                        }
                    }, agentService.firstMessage(CHAT_ID, "buzz", "task-3"));

                    agentService.handleEvent(turn, prompt("task-3"));
                }))
                .expectErrorMessage("connection refused")
                .verify();
    }

    /**
     * A prompt that cannot be raised ends the turn as it would without one, so the user can still type.
     */
    @Test
    void aPromptThatCannotBeRaisedEndsTheTurnNormally() {
        when(openTasks.open(CHAT_ID, AGENT, "task-3")).thenReturn(Mono.empty());
        when(elicitationService.prepareElicitation(CHAT_ID)).thenReturn(new ElicitationService.ElicitationHandle(ELICITATION_ID));
        doThrow(new IllegalStateException("unwritable")).when(elicitationService)
                .emitElicitation(eq(CHAT_ID), eq(ELICITATION_ID), any(ElicitationEvent.class));

        StepVerifier.create(turnOf(turn -> agentService.handleEvent(turn, prompt("task-3"))))
                .verifyComplete();

        verify(elicitationService, never()).awaitResultAsync(any(), any());
    }

    @Test
    void aPromptOnATaskEventIsRaisedAfterItsArtifacts() {
        promptIsRaised(Mono.never());

        Task waiting = Task.builder()
                .id("task-3")
                .contextId("context-1")
                .status(new TaskStatus(TaskState.TASK_STATE_INPUT_REQUIRED, promptMessage(), null))
                .artifacts(List.of(artifact("Face-off! ")))
                .build();

        StepVerifier.create(turnOf(turn -> agentService.handleEvent(turn, new TaskEvent(waiting))))
                .expectNext("Face-off! ")
                .expectNoEvent(Duration.ofMillis(100))
                .thenCancel()
                .verify();

        verify(elicitationService).emitElicitation(eq(CHAT_ID), eq(ELICITATION_ID), any(ElicitationEvent.class));
    }

    /**
     * An agent may report the same waiting state twice, as a task snapshot and as a status update; the
     * user must be asked once.
     */
    @Test
    void aSecondPromptWhileOneWaitsIsIgnored() {
        promptIsRaised(Mono.never());

        Task waiting = Task.builder()
                .id("task-3")
                .contextId("context-1")
                .status(new TaskStatus(TaskState.TASK_STATE_INPUT_REQUIRED, promptMessage(), null))
                .build();

        StepVerifier.create(turnOf(turn -> {
                    agentService.handleEvent(turn, prompt("task-3"));
                    agentService.handleEvent(turn, new TaskEvent(waiting));
                }))
                .expectSubscription()
                .expectNoEvent(Duration.ofMillis(100))
                .thenCancel()
                .verify();

        verify(elicitationService).prepareElicitation(CHAT_ID);
        verify(elicitationService).emitElicitation(eq(CHAT_ID), eq(ELICITATION_ID), any(ElicitationEvent.class));
        verify(elicitationService).awaitResultAsync(CHAT_ID, ELICITATION_ID);
    }

    /**
     * A cancelled turn saves nothing and asks nothing, even when the agent's events arrive after the
     * cancel.
     */
    @Test
    void eventsAfterACancelAreIgnored() {
        when(openTasks.open(CHAT_ID, AGENT, "task-3")).thenReturn(Mono.empty());
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());

        AtomicReference<A2AAgentService.DelegatedTurn> cancelled = new AtomicReference<>();

        StepVerifier.create(turnOf(cancelled::set))
                .expectSubscription()
                .thenCancel()
                .verify();

        agentService.handleEvent(cancelled.get(), text("task-3", "late text"));
        agentService.handleEvent(cancelled.get(), prompt("task-3"));
        agentService.handleEvent(cancelled.get(), status("task-3", TaskState.TASK_STATE_COMPLETED));

        verifyNoInteractions(chatMessageService, elicitationService);
    }

    @Test
    void cancellingTheTurnWhileAPromptWaitsDropsTheWait() {
        PublisherProbe<McpSchema.ElicitResult> answer = PublisherProbe.of(Mono.never());
        promptIsRaised(answer.mono());

        StepVerifier.create(turnOf(turn -> agentService.handleEvent(turn, prompt("task-3"))))
                .expectSubscription()
                .expectNoEvent(Duration.ofMillis(100))
                .thenCancel()
                .verify();

        answer.assertWasSubscribed();
        answer.assertWasCancelled();
    }

    /**
     * A person deciding is never timed out by the agent timeout; once the answer goes out, an agent that
     * goes quiet is.
     */
    @Test
    void theAgentTimeoutIsPausedWhileAPromptWaitsAndResumesOnceTheAnswerIsSent() {
        Sinks.One<McpSchema.ElicitResult> answer = Sinks.one();
        promptIsRaised(answer.asMono());

        StepVerifier.withVirtualTime(() -> turnOf(turn -> {
                    turn.start(_ -> {
                    }, agentService.firstMessage(CHAT_ID, "buzz", "task-3"));
                    agentService.handleEvent(turn, prompt("task-3"));
                }))
                .expectSubscription()
                .expectNoEvent(AGENT_TIMEOUT.multipliedBy(20))
                .then(() -> answer.tryEmitValue(new McpSchema.ElicitResult(McpSchema.ElicitResult.Action.ACCEPT,
                        Map.of("choice", "play"))))
                .thenAwait(AGENT_TIMEOUT)
                .expectError(TimeoutException.class)
                .verify();
    }

    @Test
    void anAgentThatGoesQuietTimesTheTurnOut() {
        StepVerifier.withVirtualTime(() -> turnOf(turn ->
                        turn.start(_ -> {
                        }, agentService.firstMessage(CHAT_ID, "buzz", null))))
                .expectSubscription()
                .thenAwait(AGENT_TIMEOUT)
                .expectError(TimeoutException.class)
                .verify();

        verifyNoInteractions(chatMessageService);
    }

    @Test
    void theFirstMessageCarriesTheCallersMetadata() {
        Message withZone = agentService.firstMessage(CHAT_ID, "errors?", null,
                Map.of(A2AAgentService.TIME_ZONE_METADATA_KEY, "America/Chicago"));
        Message withoutZone = agentService.firstMessage(CHAT_ID, "errors?", null);

        assertThat(withZone.metadata()).containsEntry(A2AAgentService.TIME_ZONE_METADATA_KEY, "America/Chicago");
        assertThat(withoutZone.metadata() == null || withoutZone.metadata().isEmpty()).isTrue();
    }

    @Test
    void theCallersMetadataNamesTheChatOwnerAndTheirTimeZone() {
        UUID ownerId = UUID.randomUUID();
        com.solesonic.model.chat.history.Chat chat = new com.solesonic.model.chat.history.Chat();
        chat.setUserId(ownerId);
        when(chatRepository.findById(CHAT_ID)).thenReturn(java.util.Optional.of(chat));
        when(userPreferencesService.getZone(ownerId)).thenReturn(java.time.ZoneId.of("America/Denver"));

        assertThat(agentService.callerMetadata(CHAT_ID)).isEqualTo(Map.of(
                A2AAgentService.USER_ID_METADATA_KEY, ownerId.toString(),
                A2AAgentService.TIME_ZONE_METADATA_KEY, "America/Denver"));
    }

    @Test
    void aSharedMessageCarriesTheOwnersZoneAndNoUserId() {
        UUID ownerId = UUID.randomUUID();
        com.solesonic.model.chat.history.Chat chat = new com.solesonic.model.chat.history.Chat();
        chat.setUserId(ownerId);
        when(chatRepository.findById(CHAT_ID)).thenReturn(java.util.Optional.of(chat));
        when(userPreferencesService.getZone(ownerId)).thenReturn(java.time.ZoneId.of("America/Denver"));

        assertThat(agentService.sharedMessage(CHAT_ID, A2AParticipantMessage.typed("towel", "Sam", List.of("Alex", "Sam")), null).metadata())
                .containsEntry(A2AAgentService.TIME_ZONE_METADATA_KEY, "America/Denver")
                .doesNotContainKey(A2AAgentService.USER_ID_METADATA_KEY);
    }

    @Test
    void anUnknownChatHasOnlyTheDefaultZone() {
        when(chatRepository.findById(CHAT_ID)).thenReturn(java.util.Optional.empty());

        assertThat(agentService.callerMetadata(CHAT_ID))
                .isEqualTo(Map.of(A2AAgentService.TIME_ZONE_METADATA_KEY, "America/New_York"));
    }

    @Test
    void anAcceptedAnswerCarriesTheCallersMetadataAgain() {
        promptIsRaised(Mono.just(new McpSchema.ElicitResult(McpSchema.ElicitResult.Action.ACCEPT, Map.of("choice", "play"))));
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());

        Map<String, Object> callerMetadata = Map.of(A2AAgentService.USER_ID_METADATA_KEY, UUID.randomUUID().toString());
        List<Message> sent = new ArrayList<>();

        StepVerifier.create(turnOf(turn -> {
                    turn.callerMetadata(callerMetadata);
                    turn.start(outgoing -> {
                        sent.add(outgoing);

                        if (sent.size() == 2) {
                            agentService.handleEvent(turn, text("task-3", "Saved."));
                            agentService.handleEvent(turn, status("task-3", TaskState.TASK_STATE_COMPLETED));
                        }
                    }, agentService.firstMessage(CHAT_ID, "jobs", "task-3", callerMetadata));

                    agentService.handleEvent(turn, prompt("task-3"));
                }))
                .expectNext("Saved.")
                .verifyComplete();

        assertThat(sent).hasSize(2);
        assertThat(sent.get(0).metadata()).isEqualTo(callerMetadata);
        assertThat(sent.get(1).metadata()).isEqualTo(callerMetadata);
    }

    @Test
    void theTimeZoneIsTheChatOwnersAndAFailedLookupSendsTheDefault() {
        UUID ownerId = UUID.randomUUID();
        com.solesonic.model.chat.history.Chat chat = new com.solesonic.model.chat.history.Chat();
        chat.setUserId(ownerId);
        org.mockito.Mockito.when(chatRepository.findById(CHAT_ID)).thenReturn(java.util.Optional.of(chat));
        org.mockito.Mockito.when(userPreferencesService.getZone(ownerId)).thenReturn(java.time.ZoneId.of("Asia/Tokyo"));

        assertThat(agentService.timeZone(CHAT_ID)).isEqualTo(java.time.ZoneId.of("Asia/Tokyo"));

        org.mockito.Mockito.when(chatRepository.findById(CHAT_ID)).thenThrow(new IllegalStateException("db down"));
        assertThat(agentService.timeZone(CHAT_ID)).isEqualTo(java.time.ZoneId.of("America/New_York"));
    }

    private static Artifact card(String activityType, Object content) {
        return Artifact.builder()
                .artifactId("activity-1")
                .name("activity")
                .parts(new DataPart(Map.of("activity", Map.of("activityType", activityType, "content", content))))
                .build();
    }

    @Test
    void anAgentsCardIsShownOnce_aheadOfItsReplyAndNeverAsText() {
        Map<String, Object> content = Map.of("title", "NBA schedule", "games", List.of());
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());

        StepVerifier.create(turnOf(turn -> {
                    agentService.handleEvent(turn, update(new TaskArtifactUpdateEvent("task-1", card("schedule", content), "context-1", false, true, null)));
                    agentService.handleEvent(turn, new TaskEvent(task("task-1", TaskState.TASK_STATE_COMPLETED,
                            List.of(card("schedule", content), artifact("Two games today.")))));
                }))
                .expectNext("Two games today.")
                .verifyComplete();

        verify(activityCards).showWithoutWaiting(CHAT_ID, "schedule", content);
    }

    @Test
    void everyTypeOfCardAnAgentMaySendIsShown() {
        Map<String, Object> content = Map.of("title", "NBA");
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());

        for (String type : List.of("standings", "player", "team-stats", "leaders", "injuries", "box-score", "watch", "products", "recipe", "places", "tour-dates",
                "itinerary", "log-errors", "log-health", "log-timeline", "network-usage", "issues", "pull-requests", "code-review", "jobs")) {
            StepVerifier.create(turnOf(turn -> agentService.handleEvent(turn, new TaskEvent(
                            task("task-1", TaskState.TASK_STATE_COMPLETED, List.of(card(type, content), artifact("Done.")))))))
                    .expectNext("Done.")
                    .verifyComplete();

            verify(activityCards).showWithoutWaiting(CHAT_ID, type, content);
        }
    }

    @Test
    void aCardAgentsMayNotSend_orATooLargeOne_isDropped() {
        when(openTasks.close(CHAT_ID, AGENT)).thenReturn(Mono.empty());
        for (Artifact artifact : List.of(card("calendar", Map.of()), card("schedule", "text"), card("schedule", Map.of("title", "x".repeat(70_000))))) {
            StepVerifier.create(turnOf(turn -> agentService.handleEvent(turn, new TaskEvent(
                            task("task-1", TaskState.TASK_STATE_COMPLETED, List.of(artifact, artifact("Two games today.")))))))
                    .expectNext("Two games today.")
                    .verifyComplete();
        }

        verifyNoInteractions(activityCards);
    }
}
