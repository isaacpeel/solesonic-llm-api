package com.solesonic.tools;

import com.solesonic.exception.llm.LlmKeyMissingException;
import com.solesonic.exception.video.VideoGenerationException;
import com.solesonic.model.video.GeneratedVideoSummary;
import com.solesonic.model.video.VideoGenerationErrorCode;
import com.solesonic.model.video.VideoStatus;
import com.solesonic.service.chat.events.NotificationService;
import com.solesonic.service.video.VideoGenerationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.model.ToolContext;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.solesonic.model.image.MediaOrientation.LANDSCAPE;
import static com.solesonic.mcp.client.IdentityToolCallback.USER_ID;
import static com.solesonic.service.prompt.PromptService.CHAT_ID;
import static com.solesonic.service.prompt.PromptService.REFERENCE_ATTACHMENT_IDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VideoGenerationToolTest {

    private static final UUID USER = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID CHAT = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final UUID ATTACHMENT = UUID.fromString("00000000-0000-0000-0000-0000000000f1");

    @Mock
    private VideoGenerationService videoGenerationService;
    @Mock
    private NotificationService notificationService;

    private VideoGenerationTool videoGenerationTool;

    @BeforeEach
    void setUp() {
        videoGenerationTool = new VideoGenerationTool(videoGenerationService, notificationService);
    }

    @Test
    void startsTheVideoAnnouncesItAndTellsTheModelItCannotSeeIt() {
        GeneratedVideoSummary summary = summary(30);
        when(videoGenerationService.startInChat("a fox in snow", 30, LANDSCAPE, List.of(ATTACHMENT), USER, CHAT)).thenReturn(summary);

        String result = videoGenerationTool.generateVideo("a fox in snow", 30, null, context(true));

        verify(notificationService).emitGeneratedVideo(CHAT, summary);
        assertThat(result).contains("has started").contains("30 seconds").contains("about 41 minutes")
                .contains(summary.videoId().toString()).contains("You cannot see this video");
    }

    @Test
    void passesNoLengthWhenTheUserGaveNone() {
        when(videoGenerationService.startInChat("a fox", null, LANDSCAPE, List.of(ATTACHMENT), USER, CHAT)).thenReturn(summary(5));

        assertThat(videoGenerationTool.generateVideo("a fox", null, null, context(true))).contains("5 seconds");
    }

    @Test
    void explainsARefusal() {
        when(videoGenerationService.startInChat(any(), any(), any(), any(), any(), any()))
                .thenThrow(new VideoGenerationException(VideoGenerationErrorCode.RATE_LIMITED));

        String result = videoGenerationTool.generateVideo("a fox", 5, null, context(true));

        assertThat(result).contains("could not be started").contains(VideoGenerationErrorCode.RATE_LIMITED.userMessage());
        verifyNoInteractions(notificationService);
    }

    @Test
    void explainsAMissingKey() {
        when(videoGenerationService.startInChat(any(), any(), any(), any(), any(), any())).thenThrow(new LlmKeyMissingException());

        assertThat(videoGenerationTool.generateVideo("a fox", 5, null, context(true))).contains("no model key");
    }

    @Test
    void startsNothingWithoutAUser() {
        assertThat(videoGenerationTool.generateVideo("a fox", 5, null, context(false))).contains("could not be started");
        verifyNoInteractions(videoGenerationService);
    }

    private static ToolContext context(boolean withUser) {
        Map<String, Object> context = new HashMap<>();
        context.put(CHAT_ID, CHAT);
        context.put(REFERENCE_ATTACHMENT_IDS, List.of(ATTACHMENT));

        if (withUser) {
            context.put(USER_ID, USER);
        }

        return new ToolContext(context);
    }

    private static GeneratedVideoSummary summary(int seconds) {
        return new GeneratedVideoSummary(UUID.randomUUID(), USER, CHAT, null, "/videos/x/content", "a fox", null,
                "solesonic-video", VideoStatus.QUEUED, 0, null, null, seconds, "1280x720", null, null, null, null, null);
    }
}
