package com.solesonic.service.a2a;

import com.solesonic.config.a2a.A2AAgentRegistry;
import com.solesonic.config.a2a.A2AClientProperties;
import com.solesonic.config.a2a.A2ATracePropagationInterceptor;
import com.solesonic.config.a2a.LiteLlmA2AAuthInterceptor;
import com.solesonic.exception.a2a.A2AAgentUnavailableException;
import com.solesonic.model.a2a.A2AActivityExtension;
import com.solesonic.model.a2a.A2AElicitationExtension;
import com.solesonic.model.a2a.A2AHandoff;
import com.solesonic.model.a2a.A2AHandoffExtension;
import com.solesonic.model.a2a.A2AParticipantMessage;
import com.solesonic.model.a2a.A2AParticipantsExtension;
import com.solesonic.model.a2a.A2APrompt;
import com.solesonic.model.a2a.A2AResponseMetadataExtension;
import com.solesonic.model.a2a.A2ASound;
import com.solesonic.model.a2a.A2ASoundExtension;
import com.solesonic.model.a2a.RegisteredAgent;
import com.solesonic.model.chat.ElicitationEvent;
import com.solesonic.model.chat.ModelCallMetadata;
import com.solesonic.model.chat.SoundCue;
import com.solesonic.model.chat.history.ChatMessage;
import com.solesonic.repository.chat.ChatRepository;
import com.solesonic.service.memory.ExpertMemories;
import com.solesonic.service.user.UserPreferencesService;
import com.solesonic.model.chat.history.Chat;
import com.solesonic.service.chat.ChatMessageService;
import com.solesonic.service.chat.PendingMessageMetadata;
import com.solesonic.service.chat.events.ActivityCards;
import com.solesonic.service.chat.events.ElicitationService;
import com.solesonic.service.chat.events.NotificationService;
import io.modelcontextprotocol.spec.McpSchema;
import org.a2aproject.sdk.client.Client;
import org.a2aproject.sdk.client.ClientEvent;
import org.a2aproject.sdk.client.MessageEvent;
import org.a2aproject.sdk.client.TaskEvent;
import org.a2aproject.sdk.client.TaskUpdateEvent;
import org.a2aproject.sdk.client.transport.jsonrpc.JSONRPCTransport;
import org.a2aproject.sdk.client.transport.jsonrpc.JSONRPCTransportConfigBuilder;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.Artifact;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.Part;
import org.a2aproject.sdk.spec.Task;
import org.a2aproject.sdk.spec.TaskArtifactUpdateEvent;
import org.a2aproject.sdk.spec.TaskState;
import org.a2aproject.sdk.spec.TaskStatusUpdateEvent;
import org.a2aproject.sdk.spec.TextPart;
import org.a2aproject.sdk.spec.UpdateEvent;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.a2aproject.sdk.client.transport.spi.interceptors.ClientCallContext;
import com.solesonic.identity.AgentIdentityService;
import com.solesonic.exception.a2a.A2AAgentAccessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.stereotype.Service;
import reactor.core.Disposable;
import reactor.core.Disposables;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Service
public class A2AAgentService {
    private static final Logger log = LoggerFactory.getLogger(A2AAgentService.class);

    /** The asking user's IANA time zone, so an agent can show times the way the user reads them. */
    public static final String TIME_ZONE_METADATA_KEY = "solesonic/timeZone";

    /**
     * The chat owner's user id, so an agent that keeps per-user state (the jobs agent) knows whose it
     * is. Only LiteLLM holds an agent's key, and only izzybot's keys are granted agents, so the agent
     * can trust it as far as it trusts that gateway.
     */
    public static final String USER_ID_METADATA_KEY = "solesonic/userId";

    private final A2AAgentRegistry agentRegistry;
    private final ChatRepository chatRepository;
    private final UserPreferencesService userPreferencesService;
    private final NotificationService notificationService;
    private final OpenTasks openTasks;
    private final ChatMessageService chatMessageService;
    private final ElicitationService elicitationService;
    private final JsonMapper jsonMapper;
    private final LiteLlmA2AAuthInterceptor liteLlmAuthInterceptor;
    private final A2ATracePropagationInterceptor tracePropagationInterceptor;
    private final Duration timeout;
    private final A2ASoundService soundService;
    private final PendingMessageMetadata pendingMessageMetadata;
    private final AgentIdentityService agentIdentityService;
    private final long maxSoundBytes;
    private final ExpertMemories expertMemories;
    private final ActivityCards activityCards;

    public A2AAgentService(A2AAgentRegistry agentRegistry,
                           NotificationService notificationService,
                           OpenTasks openTasks,
                           ChatMessageService chatMessageService,
                           ElicitationService elicitationService,
                           JsonMapper jsonMapper,
                           A2AClientProperties properties,
                           A2ASoundService soundService,
                           PendingMessageMetadata pendingMessageMetadata,
                           ChatRepository chatRepository,
                           UserPreferencesService userPreferencesService,
                           A2ATracePropagationInterceptor tracePropagationInterceptor,
                           AgentIdentityService agentIdentityService,
                           ExpertMemories expertMemories,
                           ActivityCards activityCards) {
        this.activityCards = activityCards;
        this.expertMemories = expertMemories;
        this.agentRegistry = agentRegistry;
        this.agentIdentityService = agentIdentityService;
        this.tracePropagationInterceptor = tracePropagationInterceptor;
        this.chatRepository = chatRepository;
        this.userPreferencesService = userPreferencesService;
        this.notificationService = notificationService;
        this.openTasks = openTasks;
        this.chatMessageService = chatMessageService;
        this.elicitationService = elicitationService;
        this.jsonMapper = jsonMapper;
        this.liteLlmAuthInterceptor = new LiteLlmA2AAuthInterceptor(properties.litellm().apiKey());
        this.timeout = Duration.ofSeconds(properties.timeoutSeconds());
        this.soundService = soundService;
        this.pendingMessageMetadata = pendingMessageMetadata;
        this.maxSoundBytes = properties.sound().maxBytes().toBytes();
    }

    /**
     * A LiteLLM agent is called with the virtual key alone, so the user's token never reaches the gateway.
     */
    public Flux<String> delegate(UUID chatId, String agentName, String message) {
        return delegate(chatId, agentName, message, null);
    }

    /**
     * As {@link #delegate(UUID, String, String)}, carrying the signed-in user to the agent (agentic identity):
     * every message goes with a Keycloak token for that agent alone, exchanged from {@code userToken}, as the
     * {@code X-Solesonic-Identity} header. The user's own token still never leaves.
     */
    public Flux<String> delegate(UUID chatId, String agentName, String message, @Nullable String userToken) {
        return delegate(chatId, agentName, message, userToken, Map.of(), _ -> {
        });
    }

    /**
     * As {@link #delegate(UUID, String, String, String)}, with {@code extraMetadata} added to the message's metadata
     * and every handoff the agent asks for ({@link A2AHandoffExtension}) reported to {@code onHandoff}. An expert also gets
     * the chat owner's memories ({@link ExpertMemories}). Acting on it is {@code ExpertDelegation}'s.
     */
    public Flux<String> delegate(UUID chatId, String agentName, String message, @Nullable String userToken,
                                 Map<String, Object> extraMetadata, Consumer<A2AHandoff> onHandoff) {
        //Resolved here, on the caller's thread, not inside the reactive chain.
        Map<String, Object> callerMetadata = new java.util.LinkedHashMap<>(callerMetadata(chatId));
        callerMetadata.putAll(extraMetadata);
        UUID owner = callerMetadata.get(USER_ID_METADATA_KEY) instanceof String id ? UUID.fromString(id) : null;
        callerMetadata.putAll(expertMemories.metadataFor(agentName, owner));
        Function<String, @Nullable ClientCallContext> identity = name -> agentIdentityService.callContext(userToken, name, owner);

        //The first token is exchanged here too, so a refusal surfaces before any agent is called and the later
        //messages of the turn find it cached.
        try {
            identity.apply(agentName);
        } catch (A2AAgentAccessException refused) {
            return Flux.error(refused);
        }

        return Flux.defer(() -> agentRegistry.agent(agentName)
                .map(registeredAgent -> delegate(chatId, registeredAgent,
                        activeTaskId -> firstMessage(chatId, message, activeTaskId, callerMetadata), null, callerMetadata,
                        () -> identity.apply(agentName), onHandoff))
                .orElseGet(() -> releaseUnavailableAgent(chatId, agentName)));
    }

    /**
     * A message in a session several users share. Unlike {@link #delegate(UUID, String, String)},
     * the message names its sender and the participants, every reply's turn is reported to
     * {@code listener}, and a question the agent ends on is handed to it rather than parked: the
     * participant it is for may not answer for hours. The session names its agent, so nothing here is
     * kept but the A2A task.
     */
    public Flux<String> delegateShared(UUID chatId,
                                       String agentName,
                                       A2AParticipantMessage participantMessage,
                                       A2ASessionTurnListener listener) {
        return delegateShared(chatId, agentName, participantMessage, listener, null);
    }

    /**
     * As {@link #delegateShared(UUID, String, A2AParticipantMessage, A2ASessionTurnListener)}, carrying the sender
     * of this message to the agent (agentic identity): the message is sent for them, with their identity token and
     * their own LiteLLM key, while the participants metadata still names everyone in the session.
     */
    public Flux<String> delegateShared(UUID chatId,
                                       String agentName,
                                       A2AParticipantMessage participantMessage,
                                       A2ASessionTurnListener listener,
                                       @Nullable String senderToken) {
        Supplier<@Nullable ClientCallContext> identity = () -> agentIdentityService.callContext(senderToken, agentName, null);

        try {
            identity.get();
        } catch (A2AAgentAccessException refused) {
            return Flux.error(refused);
        }

        return Flux.defer(() -> agentRegistry.agent(agentName)
                .map(registeredAgent -> delegate(chatId, registeredAgent,
                        activeTaskId -> sharedMessage(chatId, participantMessage, activeTaskId),
                        new SharedMode(participantMessage.participants(), listener), Map.of(), identity, _ -> {
                        }))
                .orElseGet(() -> Flux.error(new A2AAgentUnavailableException(agentName))));
    }

    private Flux<String> delegate(UUID chatId,
                                  RegisteredAgent registeredAgent,
                                  Function<String, Message> firstMessage,
                                  @Nullable SharedMode sharedMode,
                                  Map<String, Object> callerMetadata,
                                  Supplier<@Nullable ClientCallContext> identity,
                                  Consumer<A2AHandoff> onHandoff) {
        String agentName = registeredAgent.agentCard().name();

        return openTasks.of(chatId)
                .map(openTask -> openTask.filter(task -> task.agentName().equals(agentName)).map(OpenTasks.OpenTask::taskId))
                .flatMapMany(activeTaskId -> Flux.create(sink -> {
                    DelegatedTurn turn = turn(chatId, agentName, sink, sharedMode);
                    turn.callerMetadata(callerMetadata);
                    turn.onHandoff(onHandoff);
                    BiConsumer<ClientEvent, AgentCard> consumer = (event, _) -> handleEvent(turn, event);

                    JSONRPCTransportConfigBuilder jsonrpcTransportConfigBuilder = new JSONRPCTransportConfigBuilder()
                            .addInterceptor(liteLlmAuthInterceptor)
                            .addInterceptor(tracePropagationInterceptor);

                    Client client = Client.builder(registeredAgent.agentCard())
                            .withTransport(JSONRPCTransport.class, jsonrpcTransportConfigBuilder)
                            .addConsumer(consumer)
                            .streamingErrorHandler(error -> streamError(turn, error))
                            .build();

                    sink.onDispose(() -> {
                        turn.dispose();
                        client.close();
                    });

                    activeTaskId.ifPresent(s -> log.debug("Continuing A2A task '{}' for chat {}", s, chatId));

                    turn.start(outgoing -> client.sendMessage(outgoing, identity.get()),
                            firstMessage.apply(activeTaskId.orElse(null)));
                }));
    }

    /**
     * The A2A client reports the end of a stream to its error handler as a {@code null} error: it does so for the
     * first exchange's stream as soon as the answer to a prompt is sent on the same task. That is not a failure and
     * must not end the turn, or the agent's reply to the answer (which arrives on the new stream) is dropped and the
     * turn never finishes. A stream that really ends without a final state is still caught by the watchdog.
     */
    void streamError(DelegatedTurn turn, @Nullable Throwable error) {
        if (error == null) {
            log.debug("A2A stream for chat {} ended", turn.chatId);
            return;
        }

        turn.fail(error);
    }

    Message firstMessage(UUID chatId, String message, @Nullable String activeTaskId) {
        return firstMessage(chatId, message, activeTaskId, Map.of());
    }

    Message firstMessage(UUID chatId, String message, @Nullable String activeTaskId, Map<String, Object> callerMetadata) {
        Message.Builder builder = Message.builder()
                .role(Message.Role.ROLE_USER)
                .contextId(chatId.toString())
                .taskId(activeTaskId)
                .messageId(UUID.randomUUID().toString())
                .extensions(List.of(A2AElicitationExtension.URI, A2ASoundExtension.URI, A2AActivityExtension.URI))
                .parts(new TextPart(message));
        if (!callerMetadata.isEmpty()) {
            builder.metadata(callerMetadata);
        }
        return builder.build();
    }

    /**
     * What a one-user conversation's messages tell the agent about the caller: the chat owner's id
     * ({@link #USER_ID_METADATA_KEY}) and time zone ({@link #TIME_ZONE_METADATA_KEY}). The id is left
     * out when it cannot be resolved; an agent that needs the id refuses the turn without it.
     */
    Map<String, Object> callerMetadata(UUID chatId) {
        Map<String, Object> metadata = new java.util.LinkedHashMap<>();

        try {
            chatRepository.findById(chatId)
                    .map(Chat::getUserId)
                    .ifPresent(userId -> metadata.put(USER_ID_METADATA_KEY, userId.toString()));
        } catch (RuntimeException e) {
            log.debug("No owner for chat {}: {}", chatId, e.getMessage());
        }

        metadata.put(TIME_ZONE_METADATA_KEY, timeZone(chatId).getId());

        return Map.copyOf(metadata);
    }

    /**
     * The chat owner's time zone, or the default one when it can't be resolved. In a shared chat everyone's times
     * are in it.
     */
    public ZoneId timeZone(UUID chatId) {
        try {
            return chatRepository.findById(chatId)
                    .map(Chat::getUserId)
                    .map(userPreferencesService::getZone)
                    .orElse(UserPreferencesService.DEFAULT_TIME_ZONE);
        } catch (RuntimeException e) {
            log.debug("No time zone for chat {}: {}", chatId, e.getMessage());
            return UserPreferencesService.DEFAULT_TIME_ZONE;
        }
    }

    /**
     * Named in {@code solesonic/extensions} as well as {@code extensions}, because LiteLLM's gateway
     * may drop the latter and the participants extension is how the agent knows who is speaking. Carries
     * the owner's time zone, never their user id.
     */
    Message sharedMessage(UUID chatId, A2AParticipantMessage participantMessage, @Nullable String activeTaskId) {
        List<String> extensions = List.of(A2AElicitationExtension.URI, A2ASoundExtension.URI, A2AParticipantsExtension.URI);

        Part<?> part = participantMessage.isAnswer()
                ? A2AElicitationExtension.answerPart(participantMessage.answerContent())
                : new TextPart(participantMessage.text());

        Map<String, Object> metadata = new java.util.LinkedHashMap<>(
                A2AParticipantsExtension.metadata(participantMessage.senderName(), participantMessage.participants(), extensions));
        metadata.put(TIME_ZONE_METADATA_KEY, timeZone(chatId).getId());

        return Message.builder()
                .role(Message.Role.ROLE_USER)
                .contextId(chatId.toString())
                .taskId(activeTaskId)
                .messageId(UUID.randomUUID().toString())
                .extensions(extensions)
                .metadata(metadata)
                .parts(part)
                .build();
    }

    DelegatedTurn turn(UUID chatId, String agentName, FluxSink<String> sink) {
        return turn(chatId, agentName, sink, null);
    }

    DelegatedTurn turn(UUID chatId, String agentName, FluxSink<String> sink, @Nullable SharedMode sharedMode) {
        return new DelegatedTurn(chatId, agentName, sink, sharedMode);
    }

    /**
     * How a shared session's turn differs from a conversation's: who takes part, and where the turn
     * and the question it ends on are reported.
     */
    record SharedMode(List<String> participants, A2ASessionTurnListener listener) {
    }

    /**
     * An open task outlives the registry, so a chat can still wait on an agent that was not discovered after a restart. The task
     * is closed, so the next message is routed, and the turn fails with a message saying so even when closing it fails.
     */
    private Flux<String> releaseUnavailableAgent(UUID chatId, String agentName) {
        log.warn("A2A agent '{}' is not registered; closing its open task in chat {}", agentName, chatId);

        return openTasks.close(chatId, agentName)
                .onErrorResume(exception -> {
                    log.warn("Could not close the task of agent '{}' in chat {} ({})", agentName, chatId, exception.getClass().getSimpleName());
                    return Mono.empty();
                })
                .thenMany(Flux.error(new A2AAgentUnavailableException(agentName)));
    }

    void handleEvent(DelegatedTurn turn, ClientEvent clientEvent) {
        turn.touch();

        switch (clientEvent) {
            case TaskUpdateEvent taskUpdateEvent -> handleUpdate(turn, taskUpdateEvent.getUpdateEvent());
            case TaskEvent taskEvent -> {
                Task task = taskEvent.getTask();
                TaskState state = task.status().state();

                if (state == TaskState.TASK_STATE_INPUT_REQUIRED) {
                    log.debug("A2A agent event handler waiting for input on task '{}' for chat {}", task.id(), turn.chatId);

                    emitArtifactsIfAny(turn, task.artifacts());
                    turn.opened(task.id());

                    Optional<A2APrompt> prompt = prompt(task.status().message());

                    if (prompt.isPresent()) {
                        turn.awaitAnswer(task.id(), prompt.get());
                        return;
                    }

                    if (task.status().message() != null) {
                        emitParts(turn, task.status().message().parts());
                    }

                    turn.modelCalls(A2AResponseMetadataExtension.calls(task.metadata(), jsonMapper));
                    turn.finish();
                } else if (state.isFinal()) {
                    turn.closed(state);
                    emitArtifactsIfAny(turn, task.artifacts());
                    turn.modelCalls(A2AResponseMetadataExtension.calls(task.metadata(), jsonMapper));
                    complete(turn, state);
                }
            }
            case MessageEvent messageEvent -> {
                emitParts(turn, messageEvent.getMessage().parts());
                turn.finish();
            }
            default -> log.debug("Ignoring unknown A2A event: {}", clientEvent.getClass().getSimpleName());
        }
    }

    private void handleUpdate(DelegatedTurn turn, UpdateEvent updateEvent) {
        switch (updateEvent) {
            case TaskArtifactUpdateEvent artifactEvent -> emitArtifactUpdate(turn, artifactEvent);
            case TaskStatusUpdateEvent statusEvent -> {
                TaskState state = statusEvent.status().state();
                Message statusMessage = statusEvent.status().message();

                log.debug("Event state: {}", state);

                if (state == TaskState.TASK_STATE_INPUT_REQUIRED) {
                    log.debug("A2A agent waiting for input on task '{}' for chat {}", statusEvent.taskId(), turn.chatId);

                    turn.opened(statusEvent.taskId());

                    Optional<A2APrompt> prompt = prompt(statusMessage);

                    if (prompt.isPresent()) {
                        turn.awaitAnswer(statusEvent.taskId(), prompt.get());
                        return;
                    }

                    if (statusMessage != null) {
                        emitParts(turn, statusMessage.parts());
                    }

                    turn.modelCalls(A2AResponseMetadataExtension.calls(statusEvent.metadata(), jsonMapper));
                    turn.finish();
                } else {
                    if (statusMessage != null) {
                        emitStatusNotification(turn, statusMessage);
                    }

                    if (statusEvent.isFinal() || state.isFinal()) {
                        turn.closed(state);
                        turn.modelCalls(A2AResponseMetadataExtension.calls(statusEvent.metadata(), jsonMapper));
                        complete(turn, state);
                    }
                }
            }
            default -> log.debug("Ignoring unknown A2A update event: {}", updateEvent.getClass().getSimpleName());
        }
    }

    private Optional<A2APrompt> prompt(@Nullable Message statusMessage) {
        return Optional.ofNullable(statusMessage)
                .flatMap(message -> A2AElicitationExtension.prompt(message, jsonMapper));
    }

    private void emitStatusNotification(DelegatedTurn turn, Message a2aMessage) {
        String text = extractText(a2aMessage.parts());

        if (text.isEmpty()) {
            return;
        }

        notificationService.emitProgress(turn.chatId, a2aMessage);
        turn.progress();
    }

    private void emitArtifactUpdate(DelegatedTurn turn, TaskArtifactUpdateEvent artifactEvent) {
        Artifact artifact = artifactEvent.artifact();

        if (handoff(turn, artifact) || activity(turn, artifact)) {
            return;
        }

        Optional<A2ASound> sound = A2ASoundExtension.sound(artifact, maxSoundBytes);

        if (sound.isPresent()) {
            turn.sound(sound.get());
            return;
        }

        turn.observe(artifact);

        boolean append = Boolean.TRUE.equals(artifactEvent.append());
        turn.recordArtifact(artifact.artifactId(), extractText(artifact.parts()), append);
        emitParts(turn, artifact.parts());
    }

    /**
     * A task snapshot carries every artifact the task holds. When an answered prompt continued the task,
     * that includes the artifacts this turn already showed before the prompt, so only the ones it has
     * not shown are emitted.
     */
    private void emitArtifactsIfAny(DelegatedTurn turn, List<Artifact> artifacts) {
        if (artifacts == null) {
            return;
        }

        for (Artifact artifact : artifacts) {
            if (turn.soundCued(artifact.artifactId()) || handoff(turn, artifact) || activity(turn, artifact)) {
                continue;
            }

            Optional<A2ASound> sound = A2ASoundExtension.sound(artifact, maxSoundBytes);

            if (sound.isPresent()) {
                turn.sound(sound.get());
                continue;
            }

            turn.observe(artifact);

            String text = extractText(artifact.parts());

            if (turn.alreadyShown(artifact.artifactId(), text)) {
                continue;
            }

            turn.recordArtifact(artifact.artifactId(), text, false);
            emitParts(turn, artifact.parts());
        }
    }

    /**
     * Whether the artifact is a handoff (reported to the turn, never shown).
     */
    private boolean handoff(DelegatedTurn turn, Artifact artifact) {
        Optional<A2AHandoff> handoff = A2AHandoffExtension.handoff(artifact);
        handoff.ifPresent(turn::handoff);
        return handoff.isPresent();
    }

    /**
     * Whether the artifact is a card (shown by the turn, never as text).
     */
    private boolean activity(DelegatedTurn turn, Artifact artifact) {
        if (!A2AActivityExtension.isActivity(artifact)) {
            return false;
        }

        turn.activity(artifact);
        return true;
    }

    private void emitParts(DelegatedTurn turn, List<Part<?>> parts) {
        if (parts == null) {
            return;
        }

        parts.stream()
                .filter(part -> part instanceof TextPart)
                .map(part -> ((TextPart) part).text())
                .filter(StringUtils::isNotEmpty)
                .forEach(turn::emit);
    }

    private String extractText(List<Part<?>> parts) {
        if (parts == null) {
            return "";
        }

        return parts.stream()
                .filter(part -> part instanceof TextPart)
                .map(part -> ((TextPart) part).text())
                .filter(StringUtils::isNotEmpty)
                .collect(Collectors.joining("\n"));
    }

    private void complete(DelegatedTurn turn, TaskState state) {
        switch (state) {
            case TASK_STATE_FAILED -> turn.fail(new IllegalStateException("A2A agent task failed"));
            case TASK_STATE_REJECTED -> turn.fail(new IllegalStateException("A2A agent task rejected"));
            default -> turn.finish();
        }
    }

    /**
     * The model calls the agent reported, when it reported any, are saved with the reply like a chat
     * model's own, so the reply shows its model and speed.
     */
    private void saveReply(UUID chatId, String reply, List<ModelCallMetadata> modelCalls) {
        if (StringUtils.isBlank(reply)) {
            return;
        }

        ChatMessage chatMessage = new ChatMessage();
        chatMessage.setChatId(chatId);
        chatMessage.setMessageType(MessageType.ASSISTANT);
        chatMessage.setMessage(reply.trim());

        if (!modelCalls.isEmpty()) {
            chatMessage.setResponseMetadata(A2AResponseMetadataExtension.responseMetadata(modelCalls));
            chatMessage.setResponseMetadataCalls(modelCalls);
        }

        chatMessageService.save(chatMessage);
    }

    /**
     * One delegated turn, which stays open across any prompts the agent raises. The chat memory
     * advisor that writes the assistant row on every other route only runs inside a {@code ChatClient}
     * call, which a delegated turn never makes, so the reply is saved here: the text before a prompt
     * when the prompt is raised, so history reads in the order it happened, and the rest when the turn
     * finishes. A failed, timed-out or cancelled turn saves nothing more, as on the other routes.
     */
    final class DelegatedTurn {
        private final UUID chatId;
        private final String agentName;
        private final FluxSink<String> sink;
        private final StringBuilder segment = new StringBuilder();
        private final Disposable.Composite disposables = Disposables.composite();
        private final AtomicBoolean ended = new AtomicBoolean();
        private final AtomicBoolean awaitingAnswer = new AtomicBoolean();
        private final Map<String, String> shownArtifacts = new ConcurrentHashMap<>();
        private final Set<String> cuedSounds = ConcurrentHashMap.newKeySet();
        private final Set<String> shownActivities = ConcurrentHashMap.newKeySet();
        private final AtomicBoolean textEmitted = new AtomicBoolean();
        private final ExchangeWatchdog watchdog;
        private final @Nullable SharedMode sharedMode;
        private volatile Consumer<Message> sender = _ -> {
        };
        private volatile Map<String, Object> callerMetadata = Map.of();
        private volatile Consumer<A2AHandoff> onHandoff = _ -> {
        };
        private volatile boolean handedBack;
        /* Reported on the task's final status, so only the reply's last segment carries them. */
        private volatile List<ModelCallMetadata> modelCalls = List.of();

        private DelegatedTurn(UUID chatId, String agentName, FluxSink<String> sink, @Nullable SharedMode sharedMode) {
            this.chatId = chatId;
            this.agentName = agentName;
            this.sink = sink;
            this.sharedMode = sharedMode;
            this.watchdog = new ExchangeWatchdog(timeout, this::fail);
        }

        /**
         * Sent again with every answer to a prompt, so the agent knows the caller on each message of
         * the task, not only the first.
         */
        void modelCalls(List<ModelCallMetadata> modelCalls) {
            this.modelCalls = modelCalls;
        }

        void callerMetadata(Map<String, Object> callerMetadata) {
            this.callerMetadata = callerMetadata;
        }

        void onHandoff(Consumer<A2AHandoff> onHandoff) {
            this.onHandoff = onHandoff;
        }

        void handoff(A2AHandoff handoff) {
            log.info("A2A agent '{}' ended its turn in chat {} with a handoff: {}", agentName, chatId, handoff.action());
            handedBack = handoff.isRelease();
            onHandoff.accept(handoff);
        }

        /**
         * The agent's task waits for the user. When it handed this message back, the task was open before, and its time to live
         * runs on: a chat that has moved on for a day is no longer waited for.
         */
        void opened(String taskId) {
            if (!handedBack) {
                openTasks.open(chatId, agentName, taskId).subscribe();
            }
        }

        /**
         * The agent's task is over. One that failed isn't closed: the agent still has the conversation, so an answer to its last
         * question goes back to it, as a new task.
         */
        void closed(TaskState state) {
            if (state != TaskState.TASK_STATE_FAILED) {
                openTasks.close(chatId, agentName).subscribe();
            }
        }

        /**
         * Reports the turn a shared session's reply artifact says. Nothing for a conversation, whose
         * agent was never told who is taking part.
         */
        void observe(Artifact artifact) {
            if (sharedMode == null) {
                return;
            }

            A2AParticipantsExtension.turn(artifact, sharedMode.participants()).ifPresent(sharedMode.listener()::turn);
        }

        void start(Consumer<Message> sender, Message message) {
            this.sender = sender;
            send(message);
        }

        void touch() {
            watchdog.touch();
        }

        synchronized void emit(String text) {
            if (ended.get()) {
                return;
            }

            textEmitted.set(true);
            segment.append(text);
            sink.next(text);
        }

        void progress() {
            sink.next("");
        }

        /**
         * Records the text this turn has shown for an artifact; an appended chunk adds to what was
         * shown before it.
         */
        void recordArtifact(String artifactId, String text, boolean append) {
            if (append) {
                shownArtifacts.merge(artifactId, text, (shown, chunk) -> shown + "\n" + chunk);
                return;
            }

            shownArtifacts.put(artifactId, text);
        }

        /**
         * Whether this turn has already shown this artifact with this text. An artifact replaced under
         * the same id with new text has not been shown.
         */
        boolean alreadyShown(String artifactId, String text) {
            return text.equals(shownArtifacts.get(artifactId));
        }

        boolean soundCued(String artifactId) {
            return cuedSounds.contains(artifactId);
        }

        /**
         * Cues a sound for the reply's start frame. Only the turn's first sound is played, and only
         * before any reply text: the start frame carries one cue and is published with the first
         * chunk, so a later sound could never be heard, and storing it would only cost Redis. A task
         * snapshot repeating a sound already seen is skipped. The cue is pending before this returns,
         * while the clip is stored in the background; a failed store leaves a fetch that 404s, never a
         * failed turn.
         */
        void sound(A2ASound sound) {
            if (!cuedSounds.add(sound.cueId())) {
                return;
            }

            if (ended.get() || textEmitted.get() || cuedSounds.size() > 1) {
                log.debug("Ignoring an A2A sound for chat {}: only one, sent before the reply, is played", chatId);
                return;
            }

            SoundCue cue = soundService.cue(sound);
            pendingMessageMetadata.put(chatId, A2ASoundExtension.METADATA_KEY, cue);

            soundService.store(cue.soundId(), sound)
                    .doOnError(exception -> log.warn("Could not store the A2A sound cued for chat {} ({})", chatId,
                            exception.getClass().getSimpleName()))
                    .onErrorComplete()
                    .subscribe();
        }

        /**
         * Shows an agent's card. A task snapshot repeats the artifacts already seen, so each is shown once. A shared session
         * doesn't ask for cards.
         */
        void activity(Artifact artifact) {
            if (ended.get() || sharedMode != null || !shownActivities.add(artifact.artifactId())) {
                return;
            }

            A2AActivityExtension.activity(artifact, jsonMapper)
                    .ifPresent(activity -> activityCards.showWithoutWaiting(chatId, activity.activityType(), activity.content()));
        }

        /**
         * Parks the turn on the user's answer. Accepting sends the narrowed answer on the same task, and
         * the agent's reply streams into this same turn; anything else ends the turn and leaves the task
         * open, so the user's next typed message continues it. An agent may report the same waiting
         * state twice, as a task snapshot and as a status update, so a question already waiting is
         * asked once.
         */
        void awaitAnswer(String taskId, A2APrompt prompt) {
            if (ended.get() || !awaitingAnswer.compareAndSet(false, true)) {
                return;
            }

            //A shared session hands the question on and ends the run: its answer is the next message,
            //sent by whichever participant it is for, whenever they get to it. The task stays open.
            if (sharedMode != null) {
                sharedMode.listener().prompt(taskId, prompt);
                finish();
                return;
            }

            watchdog.pause();
            saveSegment();

            ElicitationService.ElicitationHandle handle;

            try {
                handle = elicitationService.prepareElicitation(chatId);
                elicitationService.emitElicitation(chatId, handle.elicitationId(), ElicitationEvent.form(chatId,
                        handle.elicitationId(), prompt.message(), prompt.requestedSchema(), prompt.meta()));
            } catch (RuntimeException exception) {
                log.warn("Could not raise the A2A prompt on task '{}' for chat {} ({})", taskId, chatId,
                        exception.getClass().getSimpleName());
                finish();
                return;
            }

            log.debug("A2A prompt {} raised on task '{}' for chat {}", handle.elicitationId(), taskId, chatId);

            Disposable answer = elicitationService.awaitResultAsync(chatId, handle.elicitationId())
                    .subscribe(result -> answered(taskId, result), this::fail);

            disposables.add(answer);
        }

        private void answered(String taskId, McpSchema.ElicitResult result) {
            awaitingAnswer.set(false);

            if (result.action() == McpSchema.ElicitResult.Action.ACCEPT && result.content() != null) {
                log.debug("Sending the accepted A2A prompt answer on task '{}' for chat {}", taskId, chatId);
                send(A2AElicitationExtension.answer(chatId, taskId, result.content(), callerMetadata));
                return;
            }

            finish();
        }

        private void send(Message message) {
            watchdog.arm();

            try {
                sender.accept(message);
            } catch (RuntimeException exception) {
                fail(exception);
            }
        }

        void finish() {
            if (!ended.compareAndSet(false, true)) {
                return;
            }

            watchdog.stop();
            saveSegment();
            sink.complete();
        }

        void fail(Throwable error) {
            if (!ended.compareAndSet(false, true)) {
                return;
            }

            watchdog.stop();
            sink.error(error);
        }

        void dispose() {
            ended.set(true);
            disposables.dispose();
            watchdog.stop();
        }

        private void saveSegment() {
            String reply;

            synchronized (this) {
                reply = segment.toString();
                segment.setLength(0);
            }

            saveReply(chatId, reply, modelCalls);
        }
    }
}
