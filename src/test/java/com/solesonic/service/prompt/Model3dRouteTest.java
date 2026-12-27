package com.solesonic.service.prompt;

import com.solesonic.config.a2a.A2AAgentRegistry;
import com.solesonic.model.a2a.RegisteredAgent;
import com.solesonic.service.decision.DecisionModel;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class Model3dRouteTest {

    @Mock
    private DecisionModel decisionModel;

    @Mock
    private A2AAgentRegistry agentRegistry;

    private Model3dRoute route() {
        return new Model3dRoute(decisionModel, agentRegistry, 0.5, "model3d");
    }

    private void answers(String message, OptionalDouble probability) {
        when(decisionModel.probability(anyString(), eq(Map.of("message", message)), eq(Model3dRoute.MODEL_3D_REQUEST)))
                .thenReturn(probability);
    }

    @Test
    void aRequestAtTheThresholdIsRoutedAndNoAnswerIsNoRoute() {
        when(agentRegistry.agent("model3d")).thenReturn(Optional.of(mock(RegisteredAgent.class)));
        answers("I want to build an stl", OptionalDouble.of(0.5));
        answers("what is an STL file", OptionalDouble.of(0.35));
        answers("hello", OptionalDouble.empty());

        assertThat(route().applies("I want to build an stl")).isTrue();
        assertThat(route().applies("what is an STL file")).isFalse();
        assertThat(route().applies("hello")).isFalse();
    }

    @Test
    void whileTheExpertIsNotRegisteredTheDecisionModelIsNotAsked() {
        when(agentRegistry.agent("model3d")).thenReturn(Optional.empty());

        assertThat(route().applies("I want to build an stl")).isFalse();
        verifyNoInteractions(decisionModel);
    }
}
