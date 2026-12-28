package com.solesonic.service.prompt;

import com.solesonic.config.a2a.A2AAgentRegistry;
import com.solesonic.service.decision.DecisionModel;
import org.apache.commons.lang3.StringUtils;
import org.springaicommunity.typesafe.question.Noul;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * Whether a plain chat message asks for current NBA standings, scores, results or upcoming games, which the NBA agent
 * answers from ESPN's live data. Such a message goes to the agent instead of the chat model, which would otherwise
 * search the web and could present a stale copy of a standings page as today's.
 * <p>
 * On 25 labelled messages (2026-12-14) kev rated the 13 such questions 0.57 to 0.86 and the other 12 (other sports,
 * NBA history, trades, a follow-up that doesn't say what it is about, unrelated questions) 0.01 to 0.22.
 * <p>
 * Blocking; call it inside the turn's credential scope, which carries the user's key. No answer is no route, and
 * while the agent isn't registered the decision model isn't asked.
 */
@Service
public class NbaAgentRoute {

    static final Noul LIVE_NBA = Noul.builder()
            .instructions("Is this message asking for current NBA standings, game scores or results, or when NBA "
                    + "teams play next?")
            .whenTrue("a question about the NBA's current standings, a recent or live game's score or result, or "
                    + "upcoming NBA games")
            .whenFalse("anything else: other sports, NBA history, players' careers, trades or news, or a message "
                    + "that doesn't say what it's about")
            .build();

    private final DecisionModel decisionModel;
    private final A2AAgentRegistry agentRegistry;
    private final double threshold;
    private final String agentName;

    public NbaAgentRoute(DecisionModel decisionModel,
                         A2AAgentRegistry agentRegistry,
                         @Value("${solesonic.decision.nba-agent-threshold}") double threshold,
                         @Value("${solesonic.nba-agent.name}") String agentName) {
        this.decisionModel = decisionModel;
        this.agentRegistry = agentRegistry;
        this.threshold = threshold;
        this.agentName = agentName;
    }

    /**
     * The registered name of the agent such a message goes to.
     */
    public String agentName() {
        return agentName;
    }

    public boolean applies(String message) {
        if (StringUtils.isBlank(message) || agentRegistry.agent(agentName).isEmpty()) {
            return false;
        }

        return decisionModel.probability("nba agent route", Map.of("message", message), LIVE_NBA).orElse(0.0) >= threshold;
    }
}
