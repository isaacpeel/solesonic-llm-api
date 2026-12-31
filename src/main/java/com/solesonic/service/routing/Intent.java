package com.solesonic.service.routing;

import org.springaicommunity.typesafe.question.Noul;

import java.util.Map;

/**
 * One yes/no question to the decision model about a message, with the probability from which it counts as a yes. The two
 * belong together: the threshold was measured with this wording, so measure again after changing it.
 *
 * @param id    names it in the logs; no two intents of one message share it
 * @param state what the question is about besides the message, or empty
 */
public record Intent(String id, Noul question, double threshold, Kind kind, Map<String, ?> state) {

    public enum Kind {
        /** A yes makes the expert a candidate. */
        MATCH,
        /** A yes rules the expert out, whatever else matches. */
        VETO
    }

    public static Intent match(String id, Noul question, double threshold) {
        return new Intent(id, question, threshold, Kind.MATCH, Map.of());
    }

    public static Intent match(String id, Noul question, double threshold, Map<String, ?> state) {
        return new Intent(id, question, threshold, Kind.MATCH, state);
    }

    public static Intent veto(String id, Noul question, double threshold) {
        return new Intent(id, question, threshold, Kind.VETO, Map.of());
    }

    /**
     * How far {@code probability} is above the threshold, from 0 at the threshold to 1; negative below it. It makes intents
     * with different thresholds comparable.
     */
    double strength(double probability) {
        return (probability - threshold) / (1 - threshold);
    }
}
