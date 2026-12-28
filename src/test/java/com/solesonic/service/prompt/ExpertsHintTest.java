package com.solesonic.service.prompt;

import com.solesonic.service.decision.DecisionModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;
import java.util.OptionalDouble;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ExpertsHintTest {

    @Mock
    private DecisionModel decisionModel;

    private ExpertsHint expertsHint;

    @BeforeEach
    void setUp() {
        expertsHint = new ExpertsHint(decisionModel, 0.65);
    }

    private void decisionModelAnswers(String message, OptionalDouble probability) {
        when(decisionModel.probability(anyString(), eq(Map.of("message", message)), eq(ExpertsHint.NEEDS_EXPERTS)))
                .thenReturn(probability);
    }

    @Test
    void aLikelyExpertsQuestionGetsTheHint() {
        decisionModelAnswers("Who won the Celtics game last night?", OptionalDouble.of(0.87));

        assertThat(expertsHint.applies("Who won the Celtics game last night?")).isTrue();
    }

    @Test
    void belowTheThresholdThereIsNoHint() {
        decisionModelAnswers("What is the population of Canada?", OptionalDouble.of(0.43));

        assertThat(expertsHint.applies("What is the population of Canada?")).isFalse();
    }

    @Test
    void noAnswerIsNoHint() {
        decisionModelAnswers("Is Tatum playing tonight?", OptionalDouble.empty());

        assertThat(expertsHint.applies("Is Tatum playing tonight?")).isFalse();
    }

    @Test
    void aBlankMessageIsNeverSent() {
        assertThat(expertsHint.applies(" ")).isFalse();

        verifyNoInteractions(decisionModel);
    }
}
