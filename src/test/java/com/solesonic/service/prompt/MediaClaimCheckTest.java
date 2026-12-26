package com.solesonic.service.prompt;

import com.solesonic.service.decision.DecisionModel;
import com.solesonic.service.image.GeneratedImageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;
import java.util.OptionalDouble;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MediaClaimCheckTest {

    @Mock
    private DecisionModel decisionModel;

    @Mock
    private GeneratedImageService generatedImageService;

    private final UUID chatId = UUID.randomUUID();

    private MediaClaimCheck mediaClaimCheck;

    @BeforeEach
    void setUp() {
        mediaClaimCheck = new MediaClaimCheck(decisionModel, generatedImageService, 0.5, 0.5);
    }

    @Test
    void aFollowUpIsJudgedKnowingAPictureWasMade() {
        when(generatedImageService.anyInChat(chatId)).thenReturn(true);
        when(decisionModel.probability(anyString(),
                eq(Map.of("message", "Give it tinted Windows", "note", "a picture was already made in this conversation")),
                eq(MediaClaimCheck.ASKS_FOR_MEDIA))).thenReturn(OptionalDouble.of(0.5));

        assertThat(mediaClaimCheck.asksForMedia(chatId, "Give it tinted Windows")).isTrue();
    }

    @Test
    void noAnswerIsNoToBothQuestions() {
        when(decisionModel.probability(anyString(), any(), any())).thenReturn(OptionalDouble.empty());

        assertThat(mediaClaimCheck.asksForMedia(chatId, "make a picture")).isFalse();
        assertThat(mediaClaimCheck.claimsMedia("Here it is")).isFalse();
    }

    @Test
    void blankTextIsNeverSentToTheModel() {
        assertThat(mediaClaimCheck.asksForMedia(chatId, " ")).isFalse();
        assertThat(mediaClaimCheck.claimsMedia("")).isFalse();

        verifyNoInteractions(decisionModel);
    }
}
