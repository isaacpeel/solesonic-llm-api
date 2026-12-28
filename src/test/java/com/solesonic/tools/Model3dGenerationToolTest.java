package com.solesonic.tools;

import com.solesonic.exception.model3d.Model3dGenerationException;
import com.solesonic.model.model3d.Generated3dModelSummary;
import com.solesonic.model.model3d.Model3dErrorCode;
import com.solesonic.model.model3d.Model3dKind;
import com.solesonic.model.model3d.Model3dStatus;
import com.solesonic.service.chat.events.NotificationService;
import com.solesonic.service.model3d.Model3dGenerationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.solesonic.mcp.client.IdentityToolCallback.USER_ID;
import static com.solesonic.service.prompt.PromptService.CHAT_ID;
import static com.solesonic.service.prompt.PromptService.REFERENCE_ATTACHMENT_IDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class Model3dGenerationToolTest {

    private static final UUID USER = UUID.randomUUID();
    private static final UUID CHAT = UUID.randomUUID();
    private static final UUID ATTACHMENT = UUID.randomUUID();

    @Mock
    private Model3dGenerationService model3dGenerationService;
    @Mock
    private NotificationService notificationService;

    private Model3dGenerationTool model3dGenerationTool;

    @BeforeEach
    void setUp() {
        model3dGenerationTool = new Model3dGenerationTool(model3dGenerationService, notificationService);
    }

    @Test
    void aModelCallsJsonStartsAPartAndAnnouncesIt() {
        Generated3dModelSummary summary = summary(Model3dKind.PART);
        when(model3dGenerationService.start(Model3dKind.PART, "a 60 x 40 mm plate", null, List.of(ATTACHMENT), USER, CHAT)).thenReturn(started(summary, 1, 1));

        ToolCallback toolCallback = ToolCallbacks.from(model3dGenerationTool)[0];
        String result = toolCallback.call("""
                {"kind": "part", "prompt": "a 60 x 40 mm plate"}""", context(true));

        verify(notificationService).emitGenerated3dModel(CHAT, summary);
        assertThat(result).contains("has been started").contains(summary.modelId().toString()).contains("CAD").contains("You cannot see it")
                .doesNotContain("pictures");
        assertThat(toolCallback.getToolDefinition().inputSchema()).containsIgnoringCase("\"sculpt\"").containsIgnoringCase("\"part\"");
    }

    @Test
    void acceptsTheKindInCapitalsAsTheSchemaOffersIt() {
        Generated3dModelSummary summary = summary(Model3dKind.SCULPT);
        when(model3dGenerationService.start(Model3dKind.SCULPT, "a french fry", null, List.of(ATTACHMENT), USER, CHAT)).thenReturn(started(summary, 1, 1));

        String result = ToolCallbacks.from(model3dGenerationTool)[0].call("""
                {"kind": "SCULPT", "prompt": "a french fry"}""", context(true));

        assertThat(result).contains("has been started");
    }

    @Test
    void tellsTheModelTheSizeOfASculpt() {
        when(model3dGenerationService.start(any(), any(), any(), any(), any(), any())).thenReturn(started(summary(Model3dKind.SCULPT), 4, 3));

        assertThat(model3dGenerationTool.generate3dModel(Model3dKind.SCULPT, "a dragon", null, context(true))).contains("80 mm").contains("3 of the 4 pictures are used");
        assertThat(model3dGenerationTool.generate3dModel(Model3dKind.SCULPT, "a dragon", 120, context(true))).contains("120 mm");
    }

    @Test
    void explainsARefusal() {
        when(model3dGenerationService.start(any(), any(), any(), any(), any(), any()))
                .thenThrow(new Model3dGenerationException(Model3dErrorCode.RATE_LIMITED));

        assertThat(model3dGenerationTool.generate3dModel(Model3dKind.PART, "a box", null, context(true)))
                .contains("could not be started").contains(Model3dErrorCode.RATE_LIMITED.userMessage());
        verifyNoInteractions(notificationService);
    }

    @Test
    void startsNothingWithoutAUserOrAKind() {
        assertThat(model3dGenerationTool.generate3dModel(Model3dKind.PART, "a box", null, context(false))).contains("could not be started");
        assertThat(model3dGenerationTool.generate3dModel(null, "a box", null, context(true))).contains("kind must be");
        verifyNoInteractions(model3dGenerationService);
    }

    private static Model3dGenerationService.Started started(Generated3dModelSummary summary, int attachedPictures, int usedPictures) {
        return new Model3dGenerationService.Started(summary, attachedPictures, usedPictures);
    }

    private static ToolContext context(boolean withUser) {
        Map<String, Object> context = new HashMap<>(Map.of(CHAT_ID, CHAT, REFERENCE_ATTACHMENT_IDS, List.of(ATTACHMENT)));

        if (withUser) {
            context.put(USER_ID, USER);
        }

        return new ToolContext(context);
    }

    private static Generated3dModelSummary summary(Model3dKind kind) {
        return new Generated3dModelSummary(UUID.randomUUID(), CHAT, null, kind, "p", "/3d-models/x/content", kind.formats(),
                Model3dStatus.QUEUED, 0, null, null, null, null, null, null, null, null, false, null);
    }
}
