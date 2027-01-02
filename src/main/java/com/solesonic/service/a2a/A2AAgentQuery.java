package com.solesonic.service.a2a;

import java.util.function.Consumer;
import com.solesonic.exception.a2a.A2AAgentAccessException;
import com.solesonic.identity.AgentIdentityService;
import org.a2aproject.sdk.client.transport.spi.interceptors.ClientCallContext;
import com.solesonic.config.a2a.A2AAgentRegistry;
import com.solesonic.config.a2a.A2AClientProperties;
import com.solesonic.config.a2a.A2ATracePropagationInterceptor;
import com.solesonic.config.a2a.LiteLlmA2AAuthInterceptor;
import com.solesonic.model.a2a.A2AActivityExtension;
import com.solesonic.model.a2a.A2AParticipantsExtension;
import com.solesonic.model.a2a.A2AResponseMetadataExtension;
import com.solesonic.model.a2a.AgentAnswer;
import com.solesonic.model.a2a.AgentAnswer.Outcome;
import com.solesonic.model.a2a.RegisteredAgent;
import com.solesonic.service.chat.events.ActivityCards;
import com.solesonic.service.chat.events.NotificationService;
import com.solesonic.service.memory.ExpertMemories;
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
import org.a2aproject.sdk.spec.TaskStatus;
import org.a2aproject.sdk.spec.TaskStatusUpdateEvent;
import org.a2aproject.sdk.spec.TextPart;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;

/**
 * Asks a registered A2A agent one question and returns its answer to the caller, for a tool that uses the answer
 * itself. Unlike {@link A2AAgentService#delegate}, nothing here reaches the chat but the agent's working statuses (shown
 * as progress) and its cards ({@link A2AActivityExtension}): the text goes to the caller, as it arrives when it asks for that; the chat's next message isn't the agent's.
 * <p>
 * The caller's metadata is the same as on the delegated route (the chat owner's id and time zone), plus
 * {@code solesonic/deadlineSeconds}, so the agent finishes before this call gives up, and the signed-in user's memories
 * for an expert ({@link ExpertMemories}). Blocks until the answer, a
 * question, a failure or the timeout.
 */
@Service
public class A2AAgentQuery {
    private static final Logger log = LoggerFactory.getLogger(A2AAgentQuery.class);

    public static final String DEADLINE_METADATA_KEY = "solesonic/deadlineSeconds";

    private final A2AAgentRegistry agentRegistry;
    private final A2AAgentService a2aAgentService;
    private final NotificationService notificationService;
    private final LiteLlmA2AAuthInterceptor liteLlmAuthInterceptor;
    private final A2ATracePropagationInterceptor tracePropagationInterceptor;
    private final AgentIdentityService agentIdentityService;
    private final JsonMapper jsonMapper;
    private final ExpertMemories expertMemories;
    private final ActivityCards activityCards;

    public A2AAgentQuery(A2AAgentRegistry agentRegistry,
                         A2AAgentService a2aAgentService,
                         NotificationService notificationService,
                         A2AClientProperties properties,
                         A2ATracePropagationInterceptor tracePropagationInterceptor,
                         AgentIdentityService agentIdentityService,
                         JsonMapper jsonMapper,
                         ExpertMemories expertMemories,
                         ActivityCards activityCards) {
        this.activityCards = activityCards;
        this.expertMemories = expertMemories;
        this.jsonMapper = jsonMapper;
        this.agentIdentityService = agentIdentityService;
        this.agentRegistry = agentRegistry;
        this.a2aAgentService = a2aAgentService;
        this.notificationService = notificationService;
        this.liteLlmAuthInterceptor = new LiteLlmA2AAuthInterceptor(properties.litellm().apiKey());
        this.tracePropagationInterceptor = tracePropagationInterceptor;
    }

    public AgentAnswer ask(UUID chatId, String agentName, String question, Duration timeout) {
        return ask(chatId, agentName, question, timeout, null, null);
    }

    /**
     * As {@link #ask(UUID, String, String, Duration)}, for the signed-in user (agentic identity): the question goes
     * with a Keycloak token for that agent alone and, when enabled, the user's own LiteLLM key. In enforce mode a user
     * who can't be carried to the agent gets {@link Outcome#FAILED} and nothing is sent.
     */
    public AgentAnswer ask(UUID chatId, String agentName, String question, Duration timeout,
                           @Nullable String userToken, @Nullable UUID userId) {
        return ask(chatId, agentName, question, timeout, userToken, userId, _ -> {
        });
    }

    /**
     * As {@link #ask(UUID, String, String, Duration, String, UUID)}, with the answer's text also given to
     * {@code onText} as it arrives, whatever the outcome turns out to be.
     */
    public AgentAnswer ask(UUID chatId, String agentName, String question, Duration timeout,
                           @Nullable String userToken, @Nullable UUID userId, Consumer<String> onText) {
        ClientCallContext callContext;

        try {
            callContext = agentIdentityService.callContext(userToken, agentName, userId);
        } catch (A2AAgentAccessException refused) {
            log.info("A2A agent '{}' for chat {}: not asked ({})", agentName, chatId, refused.getMessage());
            return AgentAnswer.of(Outcome.FAILED);
        }

        RegisteredAgent registeredAgent = agentRegistry.agent(agentName).orElse(null);

        if (registeredAgent == null) {
            log.warn("A2A agent '{}' is not registered; nothing asked for chat {}", agentName, chatId);
            return AgentAnswer.of(Outcome.UNAVAILABLE);
        }

        Map<String, Object> metadata = new LinkedHashMap<>(a2aAgentService.callerMetadata(chatId));
        metadata.put(DEADLINE_METADATA_KEY, timeout.toSeconds());
        //Here too: LiteLLM's gateway may drop the message's extensions.
        metadata.put(A2AParticipantsExtension.EXTENSIONS_KEY, List.of(A2AActivityExtension.URI));
        metadata.putAll(expertMemories.metadataFor(agentName, userId));

        Message message = Message.builder()
                .role(Message.Role.ROLE_USER)
                .contextId(chatId.toString())
                .messageId(UUID.randomUUID().toString())
                .extensions(List.of(A2AActivityExtension.URI))
                .parts(new TextPart(question))
                .metadata(Map.copyOf(metadata))
                .build();

        Collector collector = new Collector(chatId, onText);
        BiConsumer<ClientEvent, AgentCard> consumer = (event, _) -> collector.accept(event);

        JSONRPCTransportConfigBuilder transport = new JSONRPCTransportConfigBuilder()
                .addInterceptor(liteLlmAuthInterceptor)
                .addInterceptor(tracePropagationInterceptor);

        long started = System.nanoTime();
        Client client = null;

        try {
            client = Client.builder(registeredAgent.agentCard())
                    .withTransport(JSONRPCTransport.class, transport)
                    .addConsumer(consumer)
                    .streamingErrorHandler(collector::fail)
                    .build();

            client.sendMessage(message, callContext);

            AgentAnswer answer = collector.result.get(timeout.toMillis(), TimeUnit.MILLISECONDS);

            log.info("A2A agent '{}' for chat {}: {} in {} ms ({} characters)", agentName, chatId, answer.outcome(),
                    Duration.ofNanos(System.nanoTime() - started).toMillis(), answer.text().length());

            return answer;
        } catch (TimeoutException timeoutException) {
            log.warn("A2A agent '{}' for chat {}: no answer within {}", agentName, chatId, timeout);
            return AgentAnswer.of(Outcome.TIMED_OUT);
        } catch (InterruptedException interruptedException) {
            Thread.currentThread().interrupt();
            return AgentAnswer.of(Outcome.FAILED);
        } catch (ExecutionException | RuntimeException exception) {
            Throwable cause = exception instanceof ExecutionException && exception.getCause() != null
                    ? exception.getCause() : exception;
            log.warn("A2A agent '{}' for chat {} failed: {}", agentName, chatId, cause.getClass().getSimpleName());
            log.debug("A2A agent failure detail", cause);
            return AgentAnswer.of(Outcome.FAILED);
        } finally {
            if (client != null) {
                client.close();
            }
        }
    }

    /**
     * Gathers one turn's events: artifact text (appended chunks joined), working statuses as progress, and the
     * outcome when the task ends or asks a question.
     */
    final class Collector {
        private final UUID chatId;
        private final Map<String, StringBuilder> artifacts = new LinkedHashMap<>();
        final CompletableFuture<AgentAnswer> result = new CompletableFuture<>();

        private final Consumer<String> onText;
        private String reported = "";
        private final Set<String> shownCards = new HashSet<>();
        private final List<String> cards = new ArrayList<>();

        Collector(UUID chatId, Consumer<String> onText) {
            this.chatId = chatId;
            this.onText = onText;
        }

        synchronized void accept(ClientEvent clientEvent) {
            switch (clientEvent) {
                case TaskUpdateEvent taskUpdateEvent -> {
                    switch (taskUpdateEvent.getUpdateEvent()) {
                        case TaskArtifactUpdateEvent artifactEvent -> artifact(artifactEvent.artifact(),
                                Boolean.TRUE.equals(artifactEvent.append()));
                        case TaskStatusUpdateEvent statusEvent -> status(statusEvent.status(), statusEvent.isFinal(),
                                statusEvent.metadata());
                        default -> log.debug("Ignoring A2A update {}", taskUpdateEvent.getUpdateEvent().getClass().getSimpleName());
                    }
                }
                case TaskEvent taskEvent -> {
                    Task task = taskEvent.getTask();
                    if (task.artifacts() != null) {
                        task.artifacts().forEach(artifact -> artifact(artifact, false));
                    }
                    status(task.status(), task.status().state().isFinal(), task.metadata());
                }
                case MessageEvent messageEvent -> result.complete(
                        new AgentAnswer(Outcome.ANSWERED, text(messageEvent.getMessage().parts())));
                default -> log.debug("Ignoring A2A event {}", clientEvent.getClass().getSimpleName());
            }
        }

        void fail(Throwable throwable) {
            result.completeExceptionally(throwable);
        }

        private void artifact(Artifact artifact, boolean append) {
            if (A2AActivityExtension.isActivity(artifact)) {
                card(artifact);
                return;
            }

            StringBuilder text = artifacts.computeIfAbsent(artifact.artifactId(), _ -> new StringBuilder());
            if (!append) {
                text.setLength(0);
            }
            text.append(text(artifact.parts()));
            report();
        }

        /** Shown once: a final snapshot repeats it. One that comes after the caller gave up is dropped. */
        private void card(Artifact artifact) {
            if (result.isDone() || !shownCards.add(artifact.artifactId())) {
                return;
            }

            A2AActivityExtension.activity(artifact, jsonMapper).ifPresent(activity -> {
                activityCards.showWithoutWaiting(chatId, activity.activityType(), activity.content());
                cards.add(jsonMapper.writeValueAsString(activity.content()));
            });
        }

        /**
         * Only what is new: a final snapshot repeats the whole text. Text the agent replaced can't be taken back.
         */
        private void report() {
            String whole = String.join("", artifacts.values());

            if (whole.length() > reported.length() && whole.startsWith(reported)) {
                onText.accept(whole.substring(reported.length()));
                reported = whole;
            }
        }

        private void status(TaskStatus status, boolean isFinal, @Nullable Map<String, Object> metadata) {
            TaskState state = status.state();
            String statusText = status.message() == null ? "" : text(status.message().parts());

            if (state == TaskState.TASK_STATE_INPUT_REQUIRED) {
                result.complete(new AgentAnswer(Outcome.NEEDS_INPUT, statusText));
            } else if (state == TaskState.TASK_STATE_COMPLETED) {
                result.complete(new AgentAnswer(Outcome.ANSWERED, answer(),
                        A2AResponseMetadataExtension.calls(metadata, jsonMapper), List.copyOf(cards)));
            } else if (isFinal || state.isFinal()) {
                result.complete(new AgentAnswer(Outcome.FAILED, statusText));
            } else if (state == TaskState.TASK_STATE_WORKING && status.message() != null && !statusText.isBlank()) {
                notificationService.emitProgress(chatId, status.message());
            }
        }

        private String answer() {
            return artifacts.values().stream().map(StringBuilder::toString).collect(Collectors.joining()).strip();
        }
    }

    private static String text(@Nullable List<Part<?>> parts) {
        if (parts == null) {
            return "";
        }

        return parts.stream()
                .filter(part -> part instanceof TextPart)
                .map(part -> ((TextPart) part).text())
                .filter(StringUtils::isNotEmpty)
                .collect(Collectors.joining());
    }
}
