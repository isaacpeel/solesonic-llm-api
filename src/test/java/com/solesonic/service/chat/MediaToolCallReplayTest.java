package com.solesonic.service.chat;

import com.solesonic.model.image.GeneratedImageSummary;
import com.solesonic.model.video.GeneratedVideoSummary;
import com.solesonic.model.video.VideoStatus;
import com.solesonic.service.image.GeneratedImageService;
import com.solesonic.service.video.GeneratedVideoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import tools.jackson.databind.json.JsonMapper;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MediaToolCallReplayTest {

    @Mock
    private GeneratedImageService generatedImageService;

    @Mock
    private GeneratedVideoService generatedVideoService;

    @Mock
    private com.solesonic.service.pipeline.PipelineRunService pipelineRunService;

    private final UUID chatId = UUID.randomUUID();
    private final UUID messageId = UUID.randomUUID();

    private MediaToolCallReplay mediaToolCallReplay;

    @BeforeEach
    void setUp() {
        mediaToolCallReplay = new MediaToolCallReplay(generatedImageService, generatedVideoService, pipelineRunService, JsonMapper.builder().build());
    }

    private GeneratedImageSummary image(UUID imageId, String prompt) {
        return new GeneratedImageSummary(imageId, UUID.randomUUID(), null, messageId, "/images/x", null, prompt, "m", null,
                1024, 1024, null, 1.0, 10, ZonedDateTime.now(), List.of(), "image/png");
    }

    private GeneratedVideoSummary video(VideoStatus status) {
        return new GeneratedVideoSummary(UUID.randomUUID(), UUID.randomUUID(), chatId, messageId, null, "a dragon", null, "m",
                status, 0, null, null, 10, "1x1", null, null, null, ZonedDateTime.now(), null);
    }

    /** Such a reply has no words, so this is all a follow-up like "move the first one" has to go on. */
    @Test
    void aCalendarCardIsReplayedWithTheEventsItShowed() {
        List<Message> replayed = mediaToolCallReplay.activities(List.of(new com.solesonic.model.chat.ActivitySnapshot(UUID.randomUUID().toString(), "calendar",
                Map.of("from", "2027-01-15", "to", "2027-01-15", "events", List.of(Map.of("id", "e1", "title", "Standup"))))));

        assertThat(((AssistantMessage) replayed.getFirst()).getToolCalls().getFirst().name()).isEqualTo("list_calendar_events");
        assertThat(((AssistantMessage) replayed.getFirst()).getToolCalls().getFirst().arguments()).isEqualTo("{\"from\":\"2027-01-15\",\"to\":\"2027-01-15\"}");
        assertThat(((ToolResponseMessage) replayed.getLast()).getResponses().getFirst().responseData()).contains("\"id\":\"e1\"", "Standup");
        assertThat(mediaToolCallReplay.activities(null)).isEmpty();
    }

    @Test
    void anExpertsScheduleCardIsReplayedWithItsGames_andAnUnknownCardIsNot() {
        List<Message> replayed = mediaToolCallReplay.activities(List.of(
                new com.solesonic.model.chat.ActivitySnapshot(UUID.randomUUID().toString(), "schedule", Map.of("title", "NBA schedule",
                        "timeZone", "America/Denver", "games", List.of(Map.of("id", "g1", "start", "2027-01-01T22:00Z")))),
                new com.solesonic.model.chat.ActivitySnapshot(UUID.randomUUID().toString(), "chart", Map.of())));

        assertThat(((AssistantMessage) replayed.getFirst()).getToolCalls()).singleElement()
                .satisfies(call -> assertThat(call.arguments()).isEqualTo("{\"question\":\"NBA schedule\"}"));
        assertThat(((ToolResponseMessage) replayed.getLast()).getResponses().getFirst().responseData())
                .contains("America/Denver", "2027-01-01T22:00Z");
    }

    @Test
    void anExpertsStatisticsCardsAreReplayedWithWhatTheyShowed() {
        for (String type : List.of("standings", "player", "team-stats", "leaders", "injuries", "box-score", "watch", "products", "recipe", "places", "tour-dates",
                "itinerary", "log-errors", "log-health", "log-timeline", "network-usage", "issues", "pull-requests", "code-review", "jobs")) {
            List<Message> replayed = mediaToolCallReplay.activities(List.of(new com.solesonic.model.chat.ActivitySnapshot(
                    UUID.randomUUID().toString(), type, Map.of("title", "Nikola Jokic", "season", "2026-27"))));

            assertThat(((AssistantMessage) replayed.getFirst()).getToolCalls()).singleElement()
                    .satisfies(call -> assertThat(call.arguments()).isEqualTo("{\"question\":\"Nikola Jokic\"}"));
            assertThat(((ToolResponseMessage) replayed.getLast()).getResponses().getFirst().responseData()).contains("2026-27");
        }
    }

    @Test
    void aQuestionIsReplayedWithItsAnswers_soTheSecondOneMeansSomething() {
        List<Message> replayed = mediaToolCallReplay.activities(List.of(new com.solesonic.model.chat.ActivitySnapshot(
                UUID.randomUUID().toString(), "question", Map.of("question", "Which size?", "options", List.of("Small", "Large"), "other", true))));

        assertThat(((AssistantMessage) replayed.getFirst()).getToolCalls()).singleElement().satisfies(call -> {
            assertThat(call.name()).isEqualTo("ask_user");
            assertThat(call.arguments()).isEqualTo("{\"question\":\"Which size?\",\"options\":[\"Small\",\"Large\"]}");
        });
    }

    @Test
    void anAgentIsToldWhatACardSaid_cutShortWhenItIsLong() {
        String said = mediaToolCallReplay.said(List.of(new com.solesonic.model.chat.ActivitySnapshot(UUID.randomUUID().toString(), "issues",
                Map.of("issues", List.of(Map.of("key", "IB-1", "summary", "x".repeat(20_000)))))));

        assertThat(said).startsWith("(Shown as a card: issues) {\"issues\":").hasSizeLessThan(13_000).endsWith("...\n");
        assertThat(mediaToolCallReplay.said(null)).isEmpty();
    }

    @Test
    void aDeployIsReplayedAsAStatusCall_soTheModelKnowsOfItWithoutAnyText() {
        when(pipelineRunService.forChat(chatId)).thenReturn(List.of(new com.solesonic.model.pipeline.PipelineRunSummary(UUID.randomUUID(),
                chatId, messageId, 5, "solesonic-llm-ui", 26, "success", 100, null, null, null, "2.1.0", "abc", "url", null, null, null)));

        List<Message> messages = mediaToolCallReplay.byMessageId(chatId).get(messageId);

        assertThat(((AssistantMessage) messages.getFirst()).getToolCalls().getFirst().name()).isEqualTo("woodpecker_get_pipeline_status");
        assertThat(messages.getLast().toString()).contains("Run 26").contains("solesonic-llm-ui").contains("success");
    }

    @Test
    void anImageIsReplayedAsItsCallAndResultWithTheWholePromptAsValidJson() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        String longPrompt = "a \"red\" truck ".repeat(40);
        when(generatedImageService.forChat(chatId)).thenReturn(List.of(image(first, longPrompt), image(second, "tinted windows")));
        when(generatedImageService.changedImageIds(chatId)).thenReturn(Set.of(second));

        List<Message> messages = mediaToolCallReplay.byMessageId(chatId).get(messageId);

        assertThat(messages).hasSize(2);

        List<AssistantMessage.ToolCall> calls = ((AssistantMessage) messages.getFirst()).getToolCalls();
        assertThat(calls).extracting(AssistantMessage.ToolCall::name).containsExactly("generate_image", "generate_image");
        assertThat(JsonMapper.builder().build().readValue(calls.getFirst().arguments(), Map.class))
                .isEqualTo(Map.of("prompt", longPrompt, "changePreviousImage", false));
        assertThat(JsonMapper.builder().build().readValue(calls.getLast().arguments(), Map.class))
                .isEqualTo(Map.of("prompt", "tinted windows", "changePreviousImage", true));

        assertThat(((ToolResponseMessage) messages.getLast()).getResponses())
                .extracting(ToolResponseMessage.ToolResponse::id).containsExactly(first.toString(), second.toString());
    }

    @Test
    void aFailedVideoIsNotReplayedAsAStartedOne() {
        when(generatedVideoService.forChat(chatId)).thenReturn(List.of(video(VideoStatus.COMPLETED), video(VideoStatus.FAILED)));

        List<Message> messages = mediaToolCallReplay.byMessageId(chatId).get(messageId);

        assertThat(((ToolResponseMessage) messages.getLast()).getResponses())
                .extracting(ToolResponseMessage.ToolResponse::responseData)
                .satisfiesExactly(started -> assertThat(started).contains("started"),
                        failed -> assertThat(failed).contains("could not be generated"));
    }

    @Test
    void aChatWithNoMediaReplaysNothing() {
        assertThat(mediaToolCallReplay.byMessageId(chatId)).isEmpty();
    }
}
