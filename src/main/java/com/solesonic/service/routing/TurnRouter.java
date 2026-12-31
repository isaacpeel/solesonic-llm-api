package com.solesonic.service.routing;

import com.solesonic.config.a2a.A2AAgentRegistry;
import com.solesonic.model.prompt.AgentSlashCommand;
import com.solesonic.service.a2a.OpenTasks;
import com.solesonic.service.a2a.OpenTasks.OpenTask;
import com.solesonic.service.chat.ChatMessageService;
import com.solesonic.service.routing.RouteDecision.ChatModel;
import com.solesonic.service.routing.RouteDecision.Command;
import com.solesonic.service.routing.RouteDecision.Expert;
import com.solesonic.service.routing.RouteDecision.Reason;
import com.solesonic.service.routing.RoutingPolicy.Candidate;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Intent-based agent routing: decides who answers a message. Rules come first, because they are certain:
 * <ol>
 *   <li>a slash command names who answers, for that message;</li>
 *   <li>a shared conversation stays with the chat model;</li>
 *   <li>so does "remind me ...", whatever it is about;</li>
 *   <li>an agent whose task waits for the user gets the message, whatever it says: "just admins" is an answer;</li>
 *   <li>the user's own reminders, calendar and tasks stay with the chat model, which has the tools.</li>
 * </ol>
 * Then the decision model is asked every expert's intents ({@link ExpertRoute}) and whether the message goes on with what an expert
 * said last ({@link ContinuingIntent}), and {@link RoutingPolicy} picks the best. Without one, or without an answer, the chat
 * model gets the message.
 * <p>
 * Blocking; call it inside the turn's credential scope, which carries the user's key. An agent that isn't registered is never chosen
 * by intent.
 */
@Service
public class TurnRouter {
    private static final Logger log = LoggerFactory.getLogger(TurnRouter.class);

    private final List<ExpertRoute> expertRoutes;
    private final A2AAgentRegistry agentRegistry;
    private final IntentClassifier intentClassifier;
    private final OpenTasks openTasks;
    private final ChatMessageService chatMessageService;

    public TurnRouter(List<ExpertRoute> expertRoutes,
                      A2AAgentRegistry agentRegistry,
                      IntentClassifier intentClassifier,
                      OpenTasks openTasks,
                      ChatMessageService chatMessageService) {
        this.expertRoutes = List.copyOf(expertRoutes);
        this.agentRegistry = agentRegistry;
        this.intentClassifier = intentClassifier;
        this.openTasks = openTasks;
        this.chatMessageService = chatMessageService;
    }

    public RouteDecision route(RoutingTurn turn) {
        RouteDecision decision = byRule(turn).orElseGet(() -> byIntent(turn));
        log.info("Chat {} routed: {}", turn.chatId(), decision);

        return decision;
    }

    /**
     * Who answers a message that an expert handed back: the chat model. It isn't routed again, so experts can't pass a message
     * between them.
     */
    public ChatModel handedBack(RoutingTurn turn) {
        if (turn.message().isBlank() || ownTools(turn)) {
            return new ChatModel(false);
        }

        return new ChatModel(RoutingPolicy.passes(ExpertsHint.INTENT, intentClassifier.classify(turn.message(), List.of(ExpertsHint.INTENT))));
    }

    /**
     * What an agent is told of the chat with the message; nothing for an agent that has no {@link ExpertRoute}.
     */
    public Map<String, Object> context(String agentName, RoutingTurn turn) {
        return expertRoutes.stream()
                .filter(expertRoute -> expertRoute.agentName().equals(agentName))
                .findFirst()
                .map(expertRoute -> expertRoute.context(turn))
                .orElse(Map.of());
    }

    private Optional<RouteDecision> byRule(RoutingTurn turn) {
        if (turn.command() instanceof AgentSlashCommand agentCommand) {
            return Optional.of(new Expert(agentCommand.command(), Reason.COMMAND));
        }

        if (turn.command() != null) {
            return Optional.of(new Command(turn.command()));
        }

        if (turn.shared() || ReminderRequest.remindMe(turn.message())) {
            return Optional.of(new ChatModel(false));
        }

        Optional<OpenTask> openTask = openTasks.of(turn.chatId()).blockOptional().flatMap(found -> found);

        if (openTask.isPresent()) {
            return openTask.map(task -> new Expert(task.agentName(), Reason.OPEN_TASK));
        }

        return ownTools(turn) ? Optional.of(new ChatModel(false)) : Optional.empty();
    }

    private static boolean ownTools(RoutingTurn turn) {
        return ReminderRequest.applies(turn.message()) || GoogleRequest.applies(turn.message());
    }

    private RouteDecision byIntent(RoutingTurn turn) {
        List<ExpertRoute> available = expertRoutes.stream()
                .filter(expertRoute -> agentRegistry.agent(expertRoute.agentName()).isPresent())
                .toList();

        List<Candidate> candidates = turn.message().isBlank() ? List.of() : candidates(turn, available);
        Map<String, Double> answers = turn.message().isBlank() ? Map.of() : answers(turn, candidates);

        return RoutingPolicy.best(candidates, answers)
                .<RouteDecision>map(candidate -> new Expert(candidate.agentName(), candidate.reason()))
                .or(() -> available.stream()
                        .filter(expertRoute -> expertRoute.claims(turn))
                        .findFirst()
                        .map(expertRoute -> new Expert(expertRoute.agentName(), Reason.CLAIM)))
                .orElseGet(() -> new ChatModel(RoutingPolicy.passes(ExpertsHint.INTENT, answers)));
    }

    private Map<String, Double> answers(RoutingTurn turn, List<Candidate> candidates) {
        List<Intent> intents = new ArrayList<>(List.of(ExpertsHint.INTENT));
        candidates.forEach(candidate -> intents.addAll(candidate.intents()));

        return intentClassifier.classify(turn.message(), intents);
    }

    private List<Candidate> candidates(RoutingTurn turn, List<ExpertRoute> available) {
        List<Candidate> candidates = new ArrayList<>();

        for (ExpertRoute expertRoute : available) {
            List<Intent> intents = expertRoute.intents(turn);

            if (!intents.isEmpty()) {
                candidates.add(new Candidate(expertRoute.agentName(), Reason.INTENT, intents));
            }
        }

        continuing(turn).ifPresent(candidates::add);

        return candidates;
    }

    /**
     * The expert that wrote the chat's last reply, when the message may go on with it.
     */
    private Optional<Candidate> continuing(RoutingTurn turn) {
        return openTasks.lastAgent(turn.chatId()).blockOptional()
                .flatMap(found -> found)
                .filter(agentName -> agentRegistry.agent(agentName).isPresent())
                .flatMap(agentName -> chatMessageService.lastReply(turn.chatId())
                        .filter(StringUtils::isNotBlank)
                        .map(reply -> new Candidate(agentName, Reason.CONTINUING, List.of(ContinuingIntent.of(agentName, reply)))));
    }
}
