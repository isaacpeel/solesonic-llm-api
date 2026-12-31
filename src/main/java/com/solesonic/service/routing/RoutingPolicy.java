package com.solesonic.service.routing;

import com.solesonic.service.routing.Intent.Kind;
import com.solesonic.service.routing.RouteDecision.Reason;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Chooses among the experts from the decision model's answers. An expert that a veto rules out, or that has no intent at or above
 * its threshold, is no candidate; of the others the one furthest above a threshold wins ({@link Intent#strength}), so the
 * order in which they are listed doesn't matter.
 */
final class RoutingPolicy {

    /**
     * An expert a message may go to, and why it would.
     */
    record Candidate(String agentName, Reason reason, List<Intent> intents) {
    }

    private RoutingPolicy() {
    }

    /**
     * @param answers the probability of yes by intent id; an intent without one is taken as a no
     */
    static Optional<Candidate> best(List<Candidate> candidates, Map<String, Double> answers) {
        return candidates.stream()
                .filter(candidate -> strength(candidate, answers) >= 0)
                .max(Comparator.comparingDouble(candidate -> strength(candidate, answers)));
    }

    private static double strength(Candidate candidate, Map<String, Double> answers) {
        boolean ruledOut = candidate.intents().stream()
                .anyMatch(intent -> intent.kind() == Kind.VETO && passes(intent, answers));

        if (ruledOut) {
            return Double.NEGATIVE_INFINITY;
        }

        return candidate.intents().stream()
                .filter(intent -> intent.kind() == Kind.MATCH && answers.containsKey(intent.id()))
                .mapToDouble(intent -> intent.strength(answers.get(intent.id())))
                .max()
                .orElse(Double.NEGATIVE_INFINITY);
    }

    static boolean passes(Intent intent, Map<String, Double> answers) {
        return answers.containsKey(intent.id()) && intent.strength(answers.get(intent.id())) >= 0;
    }
}
