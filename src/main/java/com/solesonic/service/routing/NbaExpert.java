package com.solesonic.service.routing;

import java.util.List;
import org.springaicommunity.typesafe.question.Noul;
import org.springframework.stereotype.Component;

/**
 * The NBA agent answers questions about current standings, scores and games from ESPN's live data. The chat model would search
 * the web and could present a stale copy of a standings page as today's.
 * <p>
 * On 25 labelled messages (2026-12-14) kev rated the 13 such questions 0.57 to 0.86 and the other 12 (other sports,
 * NBA history, trades, a follow-up that doesn't say what it is about, unrelated questions) 0.01 to 0.22.
 */
@Component
class NbaExpert implements ExpertRoute {

    static final Noul LIVE_NBA = Noul.builder()
            .instructions("Is this message asking for current NBA standings, game scores or results, or when NBA "
                    + "teams play next?")
            .whenTrue("a question about the NBA's current standings, a recent or live game's score or result, or "
                    + "upcoming NBA games")
            .whenFalse("anything else: other sports, NBA history, players' careers, trades or news, or a message "
                    + "that doesn't say what it's about")
            .build();

    @Override
    public String agentName() {
        return "nba";
    }

    /**
     * None for a message with a file, which the agent can't read.
     */
    @Override
    public List<Intent> intents(RoutingTurn turn) {
        return turn.attachmentIds().isEmpty() ? List.of(Intent.match("nba", LIVE_NBA, 0.5)) : List.of();
    }
}
