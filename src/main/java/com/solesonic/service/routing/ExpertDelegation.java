package com.solesonic.service.routing;

import com.solesonic.model.a2a.A2AHandoff;
import com.solesonic.service.a2a.A2AAgentService;
import com.solesonic.service.a2a.OpenTasks;
import com.solesonic.service.model3d.Model3dOrderService;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * The one way a private chat's message reaches an expert agent, and what follows when the agent asks for something of its own
 * (A2AHandoffExtension) once its turn has finished:
 * <ul>
 *   <li><b>release</b>: the message isn't for it. The chat model answers it. The agent's task stays open if it still waits for an
 *   answer ({@link OpenTasks}).</li>
 *   <li><b>3D model order</b>: honoured only from the 3D printing expert. The pieces that the user approved are started for the
 *   chat's owner.</li>
 * </ul>
 */
@Service
public class ExpertDelegation {
    private static final Logger log = LoggerFactory.getLogger(ExpertDelegation.class);

    static final String NO_3D_MODEL = "The 3D model could not be started.";

    private final A2AAgentService a2aAgentService;
    private final OpenTasks openTasks;
    private final Model3dOrderService model3dOrderService;

    public ExpertDelegation(A2AAgentService a2aAgentService, OpenTasks openTasks, Model3dOrderService model3dOrderService) {
        this.a2aAgentService = a2aAgentService;
        this.openTasks = openTasks;
        this.model3dOrderService = model3dOrderService;
    }

    /**
     * @param context    what the agent is told of the chat ({@link TurnRouter#context})
     * @param chatModel  the chat model's answer to the same message, for when the agent hands it back
     */
    public Flux<String> delegate(UUID chatId, @Nullable UUID userId, String agentName, String message, @Nullable String userToken,
                                 Map<String, Object> context, Supplier<Flux<String>> chatModel) {
        AtomicReference<A2AHandoff> asked = new AtomicReference<>();

        return noted(openTasks.answeredBy(chatId, agentName), chatId)
                .thenMany(a2aAgentService.delegate(chatId, agentName, message, userToken, context, asked::set))
                .concatWith(Flux.defer(() -> asked.get() == null
                        ? Flux.empty()
                        : after(chatId, userId, agentName, asked.get(), chatModel)));
    }

    private Flux<String> after(UUID chatId, @Nullable UUID userId, String agentName, A2AHandoff handoff, Supplier<Flux<String>> chatModel) {
        if (handoff.isRelease()) {
            log.info("Agent '{}' handed back a message of chat {}: the chat model answers it", agentName, chatId);

            return noted(openTasks.answeredByChatModel(chatId), chatId).thenMany(Flux.defer(chatModel));
        }

        if (!Model3dExpert.AGENT_NAME.equals(agentName) || userId == null) {
            log.warn("Ignoring a 3D model order for chat {} from '{}': not permitted", chatId, agentName);
            return Flux.just(NO_3D_MODEL);
        }

        return Mono.fromCallable(() -> model3dOrderService.start(chatId, userId, handoff.model3dOrder()).reply())
                .subscribeOn(Schedulers.boundedElastic())
                .flux();
    }

    /**
     * Which agent wrote the last reply only helps to place the next message, so failing to note it never fails a turn.
     */
    private static Mono<Void> noted(Mono<Void> note, UUID chatId) {
        return note.onErrorResume(error -> {
            log.warn("Could not note who answers chat {} ({})", chatId, error.getClass().getSimpleName());
            return Mono.empty();
        });
    }
}
