package com.solesonic.service.a2a;

import com.solesonic.config.a2a.A2AAgentRegistry;
import com.solesonic.model.a2a.A2AHandoff;
import com.solesonic.service.flags.FlaggedCommands;
import com.solesonic.service.model3d.Model3dOrderService;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Acts on the handoffs agents ask for (A2AHandoffExtension), after the turn that asked has finished.
 * <ul>
 *   <li><b>transfer</b>: honoured only from the experts orchestrator, only to a configured handoff target
 *   ({@code solesonic.a2a.handoff-targets}) that is registered and whose flag is on for the chat's owner. The chat
 *   is pinned to that agent and the carried message is sent to it in the same turn.</li>
 *   <li><b>release</b>: from the agent the chat is pinned to. The chat is unpinned and the message is answered by the
 *   default route, as if it had never been pinned.</li>
 *   <li><b>3D model order</b>: honoured only from the 3D printing expert. The pieces that the user approved are started for
 *   the chat's owner, and the chat is unpinned. When it can't be started the chat stays pinned, so the user can try
 *   again.</li>
 * </ul>
 * A transfer to anything else is ignored and logged; the user is told it couldn't be handed over.
 */
@Service
public class A2AHandoffService {
    private static final Logger log = LoggerFactory.getLogger(A2AHandoffService.class);

    static final String NO_3D_MODEL = "The 3D model could not be started.";
    static final String NOT_HANDED_OVER = "I couldn't hand this over to the %s expert right now.";

    private final A2AAgentService a2aAgentService;
    private final A2AStickyAgentService a2aStickyAgentService;
    private final A2AAgentRegistry agentRegistry;
    private final FlaggedCommands flaggedCommands;
    private final Set<String> handoffTargets;
    private final String orchestratorName;
    private final Model3dOrderService model3dOrderService;
    private final String model3dAgentName;

    public A2AHandoffService(A2AAgentService a2aAgentService,
                             A2AStickyAgentService a2aStickyAgentService,
                             A2AAgentRegistry agentRegistry,
                             FlaggedCommands flaggedCommands,
                             @Value("${solesonic.a2a.handoff-targets}") Set<String> handoffTargets,
                             @Value("${solesonic.jira-agent.orchestrator}") String orchestratorName,
                             Model3dOrderService model3dOrderService,
                             @Value("${solesonic.model3d-agent.name}") String model3dAgentName) {
        this.a2aAgentService = a2aAgentService;
        this.a2aStickyAgentService = a2aStickyAgentService;
        this.agentRegistry = agentRegistry;
        this.flaggedCommands = flaggedCommands;
        this.handoffTargets = handoffTargets;
        this.orchestratorName = orchestratorName;
        this.model3dOrderService = model3dOrderService;
        this.model3dAgentName = model3dAgentName;
    }

    /**
     * What follows a delegated turn whose agent ({@code fromAgent}) asked for {@code handoff}.
     *
     * @param afterRelease the default route for the same message, run when the chat is released
     */
    public Flux<String> after(UUID chatId, @Nullable UUID userId, String fromAgent, A2AHandoff handoff,
                              @Nullable String userToken, Supplier<Flux<String>> afterRelease) {
        return after(chatId, userId, fromAgent, handoff, userToken, _ -> Map.of(), afterRelease);
    }

    private Flux<String> after(UUID chatId, @Nullable UUID userId, String fromAgent, A2AHandoff handoff,
                               @Nullable String userToken, Function<String, Map<String, Object>> targetMetadata,
                               Supplier<Flux<String>> afterRelease) {
        if (handoff.isRelease()) {
            log.info("Agent '{}' released chat {}: answering the message on the default route", fromAgent, chatId);

            return unpin(chatId).thenMany(Flux.defer(afterRelease));
        }

        if (handoff.isModel3dOrder()) {
            if (!model3dAgentName.equals(fromAgent) || userId == null) {
                log.warn("Ignoring a 3D model order for chat {} from '{}': not permitted", chatId, fromAgent);
                return Flux.just(NO_3D_MODEL);
            }

            return Mono.fromCallable(() -> model3dOrderService.start(chatId, userId, handoff.model3dOrder()))
                    .subscribeOn(Schedulers.boundedElastic())
                    .flatMapMany(result -> (result.started() ? unpin(chatId) : Mono.<Void>empty())
                            .thenMany(Flux.just(result.reply())));
        }

        String target = handoff.agent();

        if (!orchestratorName.equals(fromAgent) || !handoffTargets.contains(target)
                || agentRegistry.agent(target).isEmpty() || !flaggedCommands.allowed(target, userId)) {
            log.warn("Ignoring a transfer of chat {} from '{}' to '{}': not a permitted handoff", chatId, fromAgent, target);
            return Flux.just(NOT_HANDED_OVER.formatted(target));
        }

        log.info("Chat {} handed from '{}' to '{}'", chatId, fromAgent, target);

        //The target's own handoffs (its release) are acted on too; it can't transfer onward (not the orchestrator).
        return a2aStickyAgentService.activate(chatId, target)
                //The metadata may be read from the database, which must not hold up the Redis thread this resumes on.
                .then(Mono.fromCallable(() -> targetMetadata.apply(target)).subscribeOn(Schedulers.boundedElastic()))
                .flatMapMany(metadata -> delegate(chatId, userId, target, handoff.message(), userToken, metadata,
                        targetMetadata, afterRelease));
    }

    private Mono<Void> unpin(UUID chatId) {
        return Mono.when(a2aStickyAgentService.deactivate(chatId), a2aStickyAgentService.deactivateTask(chatId))
                .onErrorResume(error -> {
                    log.warn("Could not unpin chat {} ({})", chatId, error.getClass().getSimpleName());
                    return Mono.empty();
                });
    }

    /**
     * A delegated turn whose handoffs are acted on: {@code after} runs once the turn has finished.
     */
    public Flux<String> delegate(UUID chatId, @Nullable UUID userId, String agentName, String message,
                                 @Nullable String userToken, Map<String, Object> extraMetadata,
                                 Supplier<Flux<String>> afterRelease) {
        return delegate(chatId, userId, agentName, message, userToken, extraMetadata, _ -> Map.of(), afterRelease);
    }

    /**
     * As above, with {@code targetMetadata} giving what a transfer's target is sent, by its name. The agent that
     * asks for the transfer doesn't get it.
     */
    public Flux<String> delegate(UUID chatId, @Nullable UUID userId, String agentName, String message,
                                 @Nullable String userToken, Map<String, Object> extraMetadata,
                                 Function<String, Map<String, Object>> targetMetadata,
                                 Supplier<Flux<String>> afterRelease) {
        java.util.concurrent.atomic.AtomicReference<A2AHandoff> asked = new java.util.concurrent.atomic.AtomicReference<>();

        return a2aAgentService.delegate(chatId, agentName, message, userToken, extraMetadata, asked::set)
                .concatWith(Flux.defer(() -> asked.get() == null
                        ? Flux.empty()
                        : after(chatId, userId, agentName, asked.get(), userToken, targetMetadata, afterRelease)));
    }
}
