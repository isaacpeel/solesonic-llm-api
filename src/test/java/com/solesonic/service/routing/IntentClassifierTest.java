package com.solesonic.service.routing;

import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.service.decision.DecisionModel;
import com.solesonic.service.llm.LlmCredentialScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springaicommunity.typesafe.question.Noul;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IntentClassifierTest {

    private static final LlmApiKey KEY = new LlmApiKey("sk-user-0000000001");
    private static final Noul QUESTION = Noul.of("Is it?");

    @Mock
    private DecisionModel decisionModel;

    /** All that is about the message alone in one call; what has a state of its own beside it. Both on the user's key. */
    @Test
    void intentsAreAskedTogetherWhenTheirStateIsTheSame() {
        Set<LlmApiKey> keys = ConcurrentHashMap.newKeySet();
        when(decisionModel.probabilities(anyString(), anyMap(), anyMap())).thenAnswer(call -> {
            keys.add(LlmCredentialScope.userKey().orElseThrow());
            return call.<Map<String, Noul>>getArgument(2).containsKey("jira") ? Map.of("jira", 0.8, "nba", 0.1) : Map.of("continuing", 0.6);
        });

        Map<String, Double> answers = LlmCredentialScope.asUser(KEY, () -> new IntentClassifier(decisionModel).classify("close it", List.of(
                Intent.match("jira", QUESTION, 0.5), Intent.match("continuing", QUESTION, 0.5, Map.of("expert", "jira")), Intent.match("nba", QUESTION, 0.5))));

        assertThat(answers).isEqualTo(Map.of("jira", 0.8, "nba", 0.1, "continuing", 0.6));
        assertThat(keys).containsExactly(KEY);
        verify(decisionModel).probabilities(anyString(), eq(Map.of("message", "close it")), eq(Map.of("jira", QUESTION, "nba", QUESTION)));
        verify(decisionModel).probabilities(anyString(), eq(Map.of("message", "close it", "expert", "jira")), eq(Map.of("continuing", QUESTION)));
        verifyNoMoreInteractions(decisionModel);
    }

    @Test
    void anIntentWithoutAnAnswerIsMissing() {
        when(decisionModel.probabilities(anyString(), anyMap(), anyMap())).thenReturn(Map.of());

        assertThat(new IntentClassifier(decisionModel).classify("hello", List.of(Intent.match("jira", QUESTION, 0.5)))).isEmpty();
    }
}
