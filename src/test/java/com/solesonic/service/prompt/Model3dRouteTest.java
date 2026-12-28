package com.solesonic.service.prompt;

import com.solesonic.config.a2a.A2AAgentRegistry;
import com.solesonic.model.a2a.RegisteredAgent;
import com.solesonic.model.chat.attachment.ChatAttachmentSummary;
import com.solesonic.model.model3d.Generated3dModel;
import com.solesonic.model.model3d.Model3dKind;
import com.solesonic.service.chat.attachment.ChatAttachmentService;
import com.solesonic.service.decision.DecisionModel;
import com.solesonic.service.model3d.Generated3dModelService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class Model3dRouteTest {

    @Mock
    private DecisionModel decisionModel;

    @Mock
    private A2AAgentRegistry agentRegistry;

    @Mock
    private Generated3dModelService generated3dModelService;

    @Mock
    private ChatAttachmentService chatAttachmentService;

    private final UUID chatId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID fileId = UUID.randomUUID();

    private boolean applies(String message, UUID... attachmentIds) {
        return new Model3dRoute(decisionModel, agentRegistry, generated3dModelService, chatAttachmentService, 0.5, "model3d")
                .applies(chatId, userId, message, Set.of(attachmentIds));
    }

    private void theChatHasAModelAndAnUploadedFile() {
        Generated3dModel generated3dModel = new Generated3dModel();
        generated3dModel.setId(UUID.randomUUID());
        generated3dModel.setKind(Model3dKind.SCULPT);
        generated3dModel.setPrompt("A wrist rest");
        generated3dModel.setWidthMm(80.0);
        generated3dModel.setDepthMm(40.0);
        generated3dModel.setHeightMm(20.0);
        when(generated3dModelService.completedForChat(chatId, userId)).thenReturn(List.of(generated3dModel));
        when(chatAttachmentService.forChat(chatId)).thenReturn(List.of(file(UUID.randomUUID(), "old.stl", "model/stl"),
                file(UUID.randomUUID(), "notes.pdf", "application/pdf"), file(fileId, "clip.step", "model/step")));
    }

    private static ChatAttachmentSummary file(UUID id, String fileName, String contentType) {
        return new ChatAttachmentSummary(id, UUID.randomUUID(), fileName, null, contentType, 10L, false, null, false, null);
    }

    private void answers(String message, OptionalDouble probability) {
        when(decisionModel.probability(anyString(), eq(Map.of("message", message)), eq(Model3dRoute.MODEL_3D_REQUEST)))
                .thenReturn(probability);
    }

    @Test
    void aRequestAtTheThresholdIsRoutedAndNoAnswerIsNoRoute() {
        when(agentRegistry.agent("model3d")).thenReturn(Optional.of(mock(RegisteredAgent.class)));
        answers("I want to build an stl", OptionalDouble.of(0.5));
        answers("what is an STL file", OptionalDouble.of(0.35));
        answers("hello", OptionalDouble.empty());

        assertThat(applies("I want to build an stl")).isTrue();
        assertThat(applies("what is an STL file")).isFalse();
        assertThat(applies("hello")).isFalse();
    }

    @Test
    void whileTheExpertIsNotRegisteredTheDecisionModelIsNotAsked() {
        when(agentRegistry.agent("model3d")).thenReturn(Optional.empty());

        assertThat(applies("I want to build an stl")).isFalse();
        verifyNoInteractions(decisionModel);
    }

    @Test
    void onceTheChatHasModelsAChangeToOneIsAskedAboutToo() {
        when(agentRegistry.agent("model3d")).thenReturn(Optional.of(mock(RegisteredAgent.class)));
        theChatHasAModelAndAnUploadedFile();
        when(decisionModel.probability(anyString(),
                eq(Map.of("message", "remove the cord", "models", List.of("A wrist rest", "clip.step", "old.stl"))),
                eq(Model3dRoute.MODEL_3D_REQUEST_OR_CHANGE))).thenReturn(OptionalDouble.of(0.8));

        assertThat(applies("remove the cord")).isTrue();
    }

    @Test
    void anAttachedModelFileGoesToTheExpertWithoutAsking() {
        when(agentRegistry.agent("model3d")).thenReturn(Optional.of(mock(RegisteredAgent.class)));
        theChatHasAModelAndAnUploadedFile();

        assertThat(applies("", fileId)).isTrue();
        assertThat(applies("", UUID.randomUUID())).isFalse();
        verifyNoInteractions(decisionModel);
    }
}
