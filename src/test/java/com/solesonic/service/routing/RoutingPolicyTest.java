package com.solesonic.service.routing;

import com.solesonic.service.routing.RouteDecision.Reason;
import com.solesonic.service.routing.RoutingPolicy.Candidate;
import org.junit.jupiter.api.Test;
import org.springaicommunity.typesafe.question.Noul;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class RoutingPolicyTest {

    private static final Noul QUESTION = Noul.of("Is it?");

    private static final Candidate JIRA = new Candidate("jira", Reason.INTENT,
            List.of(Intent.match("jira", QUESTION, 0.5), Intent.match("feature", QUESTION, 0.7)));
    private static final Candidate GITHUB = new Candidate("github", Reason.INTENT,
            List.of(Intent.match("github", QUESTION, 0.6), Intent.veto("deploy", QUESTION, 0.5)));

    private static Optional<String> best(Map<String, Double> answers) {
        return RoutingPolicy.best(List.of(JIRA, GITHUB), answers).map(Candidate::agentName);
    }

    @Test
    void anIntentCountsFromItsOwnThreshold() {
        assertThat(best(Map.of("jira", 0.5))).contains("jira");
        assertThat(best(Map.of("jira", 0.49, "feature", 0.69, "github", 0.59))).isEmpty();
        assertThat(best(Map.of("jira", 0.1, "feature", 0.7))).contains("jira");
    }

    @Test
    void theOneFurthestAboveItsThresholdWinsWhateverTheOrder() {
        Map<String, Double> answers = Map.of("jira", 0.6, "github", 0.9);

        assertThat(best(answers)).contains("github");
        assertThat(RoutingPolicy.best(List.of(GITHUB, JIRA), answers).map(Candidate::agentName)).contains("github");
        assertThat(best(Map.of("jira", 0.9, "github", 0.65))).contains("jira");
    }

    @Test
    void aVetoRulesItsExpertOutAndNoOther() {
        assertThat(best(Map.of("github", 0.95, "deploy", 0.5))).isEmpty();
        assertThat(best(Map.of("github", 0.95, "deploy", 0.49))).contains("github");
        assertThat(best(Map.of("jira", 0.6, "github", 0.95, "deploy", 0.8))).contains("jira");
    }

    @Test
    void noAnswerIsNoRoute() {
        assertThat(best(Map.of())).isEmpty();
    }
}
