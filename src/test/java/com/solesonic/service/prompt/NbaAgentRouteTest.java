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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NbaAgentRouteTest {

    @Mock
    private DecisionModel decisionModel;

    @Mock
    private A2AAgentRegistry agentRegistry;

    private NbaAgentRoute nbaAgentRoute;

    @BeforeEach
    void setUp() {
        nbaAgentRoute = new NbaAgentRoute(decisionModel, agentRegistry, 0.5, "nba");
        lenient().when(agentRegistry.agent("nba")).thenReturn(Optional.of(mock(RegisteredAgent.class)));
    }

    private void decisionModelAnswers(String message, OptionalDouble probability) {
        when(decisionModel.probability(anyString(), eq(Map.of("message", message)), eq(NbaAgentRoute.LIVE_NBA)))
                .thenReturn(probability);
    }

    @Test
    void aCurrentStandingsQuestionGoesToTheAgent() {
        decisionModelAnswers("Tell me the NBA standings", OptionalDouble.of(0.72));

        assertThat(nbaAgentRoute.applies("Tell me the NBA standings")).isTrue();
        assertThat(nbaAgentRoute.agentName()).isEqualTo("nba");
    }

    @Test
    void belowTheThresholdItDoesNot() {
        decisionModelAnswers("Who has the most NBA championships?", OptionalDouble.of(0.09));

        assertThat(nbaAgentRoute.applies("Who has the most NBA championships?")).isFalse();
    }

    @Test
    void noAnswerIsNoRoute() {
        decisionModelAnswers("Did the Celtics win?", OptionalDouble.empty());

        assertThat(nbaAgentRoute.applies("Did the Celtics win?")).isFalse();
    }

    @Test
    void whileTheAgentIsNotRegisteredTheDecisionModelIsNotAsked() {
        when(agentRegistry.agent("nba")).thenReturn(Optional.empty());

        assertThat(nbaAgentRoute.applies("Tell me the NBA standings")).isFalse();
        verifyNoInteractions(decisionModel);
    }

    @Test
    void aBlankMessageIsNeverSent() {
        assertThat(nbaAgentRoute.applies(" ")).isFalse();
        verifyNoInteractions(decisionModel);
    }
}
