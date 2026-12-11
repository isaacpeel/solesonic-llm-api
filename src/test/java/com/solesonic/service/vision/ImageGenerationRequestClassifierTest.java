package com.solesonic.service.vision;

import com.solesonic.service.decision.DecisionModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;
import java.util.OptionalDouble;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ImageGenerationRequestClassifierTest {

    @Mock
    private DecisionModel decisionModel;

    private ImageGenerationRequestClassifier imageGenerationRequestClassifier;

    @BeforeEach
    void setUp() {
        imageGenerationRequestClassifier = new ImageGenerationRequestClassifier(decisionModel, 0.5);
    }

    private void decisionModelAnswers(OptionalDouble probability) {
        when(decisionModel.probability(anyString(), any(), eq(ImageGenerationRequestClassifier.ASKS_FOR_AN_IMAGE)))
                .thenReturn(probability);
    }

    @Test
    void aLikelyYesIsAnImageGenerationRequest() {
        decisionModelAnswers(OptionalDouble.of(0.82));

        assertThat(imageGenerationRequestClassifier.requestsImageGeneration("Make him into a Viking")).isTrue();
    }

    @Test
    void anUnlikelyYesIsNot() {
        decisionModelAnswers(OptionalDouble.of(0.07));

        assertThat(imageGenerationRequestClassifier.requestsImageGeneration("describe this picture")).isFalse();
    }

    @Test
    void theThresholdItselfCounts() {
        decisionModelAnswers(OptionalDouble.of(0.5));

        assertThat(imageGenerationRequestClassifier.requestsImageGeneration("turn this into a watercolor")).isTrue();
    }

    @Test
    void noAnswerIsNotAnImageGenerationRequest() {
        decisionModelAnswers(OptionalDouble.empty());

        assertThat(imageGenerationRequestClassifier.requestsImageGeneration("Animate this")).isFalse();
    }

    /**
     * The user's words go to the decision model as data in the state, never as part of the question.
     */
    @Test
    @SuppressWarnings("unchecked")
    void sendsTheUsersWordsAsTheStateAndNotesTheAttachment() {
        decisionModelAnswers(OptionalDouble.of(0.9));

        imageGenerationRequestClassifier.requestsImageGeneration("make it a watercolor");

        ArgumentCaptor<Map<String, Object>> state = ArgumentCaptor.forClass(Map.class);
        verify(decisionModel).probability(anyString(), state.capture(), eq(ImageGenerationRequestClassifier.ASKS_FOR_AN_IMAGE));

        assertThat(state.getValue()).containsEntry("message", "make it a watercolor").containsKey("note");
    }

    @Test
    void blankWordsAreNeverSentToTheModel() {
        assertThat(imageGenerationRequestClassifier.requestsImageGeneration("  ")).isFalse();

        verifyNoInteractions(decisionModel);
    }
}
