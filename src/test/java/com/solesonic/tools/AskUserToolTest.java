package com.solesonic.tools;

import com.solesonic.service.chat.events.ActivityCards;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.solesonic.service.prompt.PromptService.CHAT_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class AskUserToolTest {

    private final UUID chatId = UUID.randomUUID();
    private final ActivityCards activityCards = mock(ActivityCards.class);
    private final AskUserTool tool = new AskUserTool(activityCards);
    private final LiveAnswer liveAnswer = new LiveAnswer();

    @Test
    void theQuestionIsTheReply_andItsAnswersAreACard() {
        liveAnswer.open();

        tool.askUser(" Which size? ", Arrays.asList("Small", null, " ", "Large", "Small"), null,
                new ToolContext(Map.of(CHAT_ID, chatId, LiveAnswer.LIVE_ANSWER, liveAnswer)));

        verify(activityCards).show(chatId, "question", Map.of("question", "Which size?", "options", List.of("Small", "Large"), "other", true));
        assertThat(liveAnswer.text()).isEqualTo("Which size?");
        assertThat(liveAnswer.finished()).isTrue();
        assertThat(liveAnswer.modelCalls()).isNull();
    }

    @Test
    void besideOtherCalls_nothingIsShownAndTheModelIsToldToAskOneThing() {
        String result = tool.askUser("Which size?", List.of("Small", "Large"), false, new ToolContext(Map.of(CHAT_ID, chatId)));

        verifyNoInteractions(activityCards);
        assertThat(result).contains("call it once more by itself");
    }

    @Test
    void withoutAnAnswerToPickOrAChat_nothingIsShown() {
        assertThat(tool.askUser("Which size?", List.of(" "), null, new ToolContext(Map.of(CHAT_ID, chatId)))).contains("Nothing was shown");
        assertThat(tool.askUser("Which size?", List.of("Small"), null, new ToolContext(Map.of()))).contains("Nothing was shown");
        verifyNoInteractions(activityCards);
    }
}
