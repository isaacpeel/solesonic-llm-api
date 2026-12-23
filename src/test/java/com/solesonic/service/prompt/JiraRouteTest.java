package com.solesonic.service.prompt;

import com.solesonic.config.a2a.A2AAgentRegistry;
import com.solesonic.model.a2a.RegisteredAgent;
import com.solesonic.service.decision.DecisionModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JiraRouteTest {

    @Mock
    private DecisionModel decisionModel;

    @Mock
    private A2AAgentRegistry agentRegistry;

    private JiraRoute jiraRoute;

    @BeforeEach
    void setUp() {
        jiraRoute = new JiraRoute(decisionModel, agentRegistry, 0.7, 0.8, "experts", "jira");
        lenient().when(agentRegistry.agent("experts")).thenReturn(Optional.of(mock(RegisteredAgent.class)));
        lenient().when(agentRegistry.agent("jira")).thenReturn(Optional.of(mock(RegisteredAgent.class)));
    }

    private void decisionModelAnswers(String message, OptionalDouble probability) {
        when(decisionModel.probability(anyString(), eq(Map.of("message", message)), eq(JiraRoute.JIRA_REQUEST)))
                .thenReturn(probability);
    }

    @Test
    void aJiraRequestAtTheThresholdIsRouted() {
        decisionModelAnswers("Move PROJ-42 to done", OptionalDouble.of(0.7));

        assertThat(jiraRoute.applies("Move PROJ-42 to done")).isTrue();
        assertThat(jiraRoute.orchestratorName()).isEqualTo("experts");
        assertThat(jiraRoute.agentName()).isEqualTo("jira");
    }

    @Test
    void belowTheThresholdOrWithoutAnAnswerItIsNot() {
        decisionModelAnswers("I hate Jira", OptionalDouble.of(0.31));
        decisionModelAnswers("What's left in this sprint?", OptionalDouble.empty());

        when(decisionModel.probability(anyString(), any(), eq(JiraRoute.FEATURE_REQUEST))).thenReturn(OptionalDouble.empty());

        assertThat(jiraRoute.applies("I hate Jira")).isFalse();
        assertThat(jiraRoute.applies("What's left in this sprint?")).isFalse();
    }

    @Test
    void planningAFeatureIsRoutedOnItsOwnThresholdWithoutMentioningJira() {
        decisionModelAnswers("Help me plan a feature", OptionalDouble.of(0.2));
        decisionModelAnswers("Help me plan a trip", OptionalDouble.of(0.1));
        when(decisionModel.probability(anyString(), eq(Map.of("message", "Help me plan a feature")), eq(JiraRoute.FEATURE_REQUEST)))
                .thenReturn(OptionalDouble.of(0.8));
        when(decisionModel.probability(anyString(), eq(Map.of("message", "Help me plan a trip")), eq(JiraRoute.FEATURE_REQUEST)))
                .thenReturn(OptionalDouble.of(0.79));

        assertThat(jiraRoute.applies("Help me plan a feature")).isTrue();
        assertThat(jiraRoute.applies("Help me plan a trip")).isFalse();
    }

    @Test
    void whileTheJiraAgentIsNotRegisteredTheDecisionModelIsNotAsked() {
        when(agentRegistry.agent("jira")).thenReturn(Optional.empty());

        assertThat(jiraRoute.applies("Make a story")).isFalse();
        verifyNoInteractions(decisionModel);
    }
}
