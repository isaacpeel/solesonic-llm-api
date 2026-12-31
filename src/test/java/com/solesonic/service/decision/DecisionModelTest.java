package com.solesonic.service.decision;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springaicommunity.typesafe.TypeSafeClient;
import org.springaicommunity.typesafe.exception.TypeSafeApiTimeoutException;
import org.springaicommunity.typesafe.question.Noul;
import org.springaicommunity.typesafe.response.NoulAnswer;
import org.springaicommunity.typesafe.response.SystemOneResponse;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DecisionModelTest {

    private static final Noul QUESTION = Noul.of("Is this a test?");
    private static final Map<String, String> STATE = Map.of("message", "hello");

    @Mock
    private TypeSafeClient decisionClient;

    @Test
    void returnsTheProbabilityOfYes() {
        when(decisionClient.systemOne(eq(STATE), anyMap()))
                .thenReturn(new SystemOneResponse("kev-serv", Map.of("answer", new NoulAnswer(0.83)), null));

        assertThat(new DecisionModel(decisionClient, "kev-serv").probability("test", STATE, QUESTION)).hasValue(0.83);
    }

    @Test
    void aFailureIsNoAnswer() {
        when(decisionClient.systemOne(eq(STATE), anyMap())).thenThrow(mock(TypeSafeApiTimeoutException.class));

        assertThat(new DecisionModel(decisionClient, "kev-serv").probability("test", STATE, QUESTION)).isEmpty();
    }

    @Test
    void noModelMeansNoCall() {
        assertThat(new DecisionModel(decisionClient, "").probability("test", STATE, QUESTION)).isEmpty();

        verifyNoInteractions(decisionClient);
    }

    @Test
    void severalQuestionsAreAskedInOneCall() {
        Map<String, Noul> questions = Map.of("jira", QUESTION, "github", QUESTION);
        when(decisionClient.systemOne(eq(STATE), eq(questions))).thenReturn(new SystemOneResponse("kev-serv",
                Map.of("jira", new NoulAnswer(0.83), "github", new NoulAnswer(0.1)), null));

        assertThat(new DecisionModel(decisionClient, "kev-serv").probabilities("routing", STATE, questions))
                .containsExactlyInAnyOrderEntriesOf(Map.of("jira", 0.83, "github", 0.1));
    }
}
