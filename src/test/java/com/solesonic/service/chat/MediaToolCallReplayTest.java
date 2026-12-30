package com.solesonic.service.chat;

import com.solesonic.model.image.GeneratedImageSummary;
import com.solesonic.model.model3d.Generated3dModelSummary;
import com.solesonic.model.model3d.Model3dKind;
import com.solesonic.model.model3d.Model3dStatus;
import com.solesonic.model.video.GeneratedVideoSummary;
import com.solesonic.model.video.VideoStatus;
import com.solesonic.service.image.GeneratedImageService;
import com.solesonic.service.model3d.Generated3dModelService;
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
    private Generated3dModelService generated3dModelService;

    @Mock
    private com.solesonic.service.pipeline.PipelineRunService pipelineRunService;

    private final UUID chatId = UUID.randomUUID();
    private final UUID messageId = UUID.randomUUID();

    private MediaToolCallReplay mediaToolCallReplay;

    @BeforeEach
    void setUp() {
        mediaToolCallReplay = new MediaToolCallReplay(generatedImageService, generatedVideoService, generated3dModelService, pipelineRunService, JsonMapper.builder().build());
    }

    private GeneratedImageSummary image(UUID imageId, String prompt) {
        return new GeneratedImageSummary(imageId, UUID.randomUUID(), null, messageId, "/images/x", null, prompt, "m", null,
                1024, 1024, null, 1.0, 10, ZonedDateTime.now(), List.of(), "image/png");
    }

    private GeneratedVideoSummary video(VideoStatus status) {
        return new GeneratedVideoSummary(UUID.randomUUID(), UUID.randomUUID(), chatId, messageId, null, "a dragon", null, "m",
                status, 0, null, null, 10, "1x1", null, null, null, ZonedDateTime.now(), null);
    }

    @Test
    void aDeployIsReplayedAsAStatusCall_soTheModelKnowsOfItWithoutAnyText() {
        when(pipelineRunService.forChat(chatId)).thenReturn(List.of(new com.solesonic.model.pipeline.PipelineRunSummary(UUID.randomUUID(),
                chatId, messageId, 5, "solesonic-llm-ui", 26, "success", 100, null, null, "2.1.0", "abc", "url", null, null)));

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
    void a3dModelIsReplayedWithItsKind() {
        when(generated3dModelService.forChat(chatId)).thenReturn(List.of(new Generated3dModelSummary(UUID.randomUUID(), chatId, messageId,
                Model3dKind.PART, "a bracket", null, List.of(), Model3dStatus.COMPLETED, 100, null, null, null, null, ZonedDateTime.now(), null, null, null, false, null)));

        List<Message> messages = mediaToolCallReplay.byMessageId(chatId).get(messageId);

        AssistantMessage.ToolCall call = ((AssistantMessage) messages.getFirst()).getToolCalls().getFirst();
        assertThat(call.name()).isEqualTo("generate_3d_model");
        assertThat(JsonMapper.builder().build().readValue(call.arguments(), Map.class)).isEqualTo(Map.of("kind", "part", "prompt", "a bracket"));
    }

    @Test
    void aChatWithNoMediaReplaysNothing() {
        assertThat(mediaToolCallReplay.byMessageId(chatId)).isEmpty();
    }
}
