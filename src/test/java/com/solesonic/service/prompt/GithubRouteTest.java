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
class GithubRouteTest {

    @Mock
    private DecisionModel decisionModel;

    @Mock
    private A2AAgentRegistry agentRegistry;

    private boolean applies(String message) {
        return new GithubRoute(decisionModel, agentRegistry, 0.5, 0.6, "github").applies(message);
    }

    private void answers(String message, OptionalDouble probability) {
        when(decisionModel.probability(anyString(), eq(Map.of("message", message)), eq(GithubRoute.GITHUB_REQUEST)))
                .thenReturn(probability);
    }

    private void suiteAnswers(String message, OptionalDouble probability) {
        when(decisionModel.probability(anyString(), eq(Map.of("message", message)), eq(GithubRoute.SUITE_QUESTION)))
                .thenReturn(probability);
    }

    @Test
    void aRequestAtTheThresholdIsRoutedAndNoAnswerIsNoRoute() {
        when(agentRegistry.agent("github")).thenReturn(Optional.of(mock(RegisteredAgent.class)));
        suiteAnswers("how do I rebase a branch", OptionalDouble.of(0.59));
        suiteAnswers("hello", OptionalDouble.empty());
        answers("merge octo/app #12", OptionalDouble.of(0.5));
        answers("how do I rebase a branch", OptionalDouble.of(0.49));
        answers("hello", OptionalDouble.empty());

        assertThat(applies("merge octo/app #12")).isTrue();
        assertThat(applies("how do I rebase a branch")).isFalse();
        assertThat(applies("hello")).isFalse();
    }

    @Test
    void aQuestionAboutTheSuiteIsRoutedByItsOwnThreshold() {
        when(agentRegistry.agent("github")).thenReturn(Optional.of(mock(RegisteredAgent.class)));
        answers("which of my projects handles sign-in?", OptionalDouble.of(0.41));
        suiteAnswers("which of my projects handles sign-in?", OptionalDouble.of(0.6));

        assertThat(applies("which of my projects handles sign-in?")).isTrue();
    }

    @Test
    void whileTheAgentIsNotRegisteredTheDecisionModelIsNotAsked() {
        when(agentRegistry.agent("github")).thenReturn(Optional.empty());

        assertThat(applies("merge octo/app #12")).isFalse();
        verifyNoInteractions(decisionModel);
    }

    @Test
    void anEmptyMessageIsNotRouted() {
        assertThat(applies(" ")).isFalse();
        verifyNoInteractions(decisionModel);
    }
}
