package com.solesonic.service.model3d;

import com.solesonic.exception.model3d.Model3dGenerationException;
import com.solesonic.model.chat.attachment.ChatAttachment;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.model3d.Generated3dModel;
import com.solesonic.model.model3d.Model3dErrorCode;
import com.solesonic.model.model3d.Model3dKind;
import com.solesonic.service.image.ReferenceImageResolver;
import com.solesonic.service.llm.UserLlmKeyService;
import com.solesonic.service.user.UserProfileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class Model3dGenerationServiceTest {

    private static final UUID USER = UUID.randomUUID();
    private static final UUID CHAT = UUID.randomUUID();

    @Mock
    private Model3dServiceClient model3dServiceClient;
    @Mock
    private Generated3dModelService generated3dModelService;
    @Mock
    private ReferenceImageResolver referenceImageResolver;
    @Mock
    private UserProfileService userProfileService;
    @Mock
    private UserLlmKeyService userLlmKeyService;

    private Model3dGenerationService model3dGenerationService;

    @BeforeEach
    void setUp() {
        model3dGenerationService = new Model3dGenerationService(model3dServiceClient, generated3dModelService, referenceImageResolver,
                userProfileService, userLlmKeyService, 1);
        lenient().when(userProfileService.username(USER)).thenReturn(Optional.of("ada"));
    }

    @Test
    void sendsTheAttachedPictureAndTheSizeOfASculptOnTheUsersOwnKey() {
        LlmApiKey llmApiKey = new LlmApiKey("sk-ada");
        when(userLlmKeyService.requireKey(USER)).thenReturn(llmApiKey);
        ChatAttachment attachment = new ChatAttachment();
        attachment.setId(UUID.randomUUID());
        attachment.setFileData(new byte[]{1, 2});
        Model3dServiceClient.ProviderModel providerModel = new Model3dServiceClient.ProviderModel(UUID.randomUUID(), "queued", 0, null, null, null);
        when(referenceImageResolver.usableAttachments(USER, List.of(attachment.getId()))).thenReturn(List.of(attachment));
        when(model3dServiceClient.create(Model3dKind.SCULPT, "a dragon", 120, attachment.getFileData(), "ada", llmApiKey)).thenReturn(providerModel);
        when(generated3dModelService.create(USER, CHAT, Model3dKind.SCULPT, "a dragon", providerModel, attachment.getId()))
                .thenReturn(new Generated3dModel());

        model3dGenerationService.start(Model3dKind.SCULPT, " a dragon ", 120, List.of(attachment.getId()), USER, CHAT);

        verify(generated3dModelService).summary(any());
    }

    @Test
    void refusesABlankPromptABadSizeAndASecondModelAtOnce() {
        refused(" ", 80, Model3dErrorCode.INVALID_PROMPT);
        refused("a dragon", 9, Model3dErrorCode.INVALID_SIZE);
        refused("a dragon", 501, Model3dErrorCode.INVALID_SIZE);
        when(generated3dModelService.countPendingForUser(USER)).thenReturn(1L);
        refused("a dragon", 80, Model3dErrorCode.RATE_LIMITED);

        verifyNoInteractions(model3dServiceClient);
    }

    @Test
    void thePiecesOfADesignDoNotBlockEachOtherButAnotherModelDoes() {
        when(generated3dModelService.countPendingForUser(USER)).thenReturn(2L);

        assertThatThrownBy(() -> model3dGenerationService.startPiece(Model3dKind.PART, "a lid", null, List.of(), USER, CHAT, 1))
                .isInstanceOf(Model3dGenerationException.class);
        verifyNoInteractions(model3dServiceClient);

        when(generated3dModelService.create(any(), any(), any(), any(), any(), any())).thenReturn(new Generated3dModel());
        model3dGenerationService.startPiece(Model3dKind.PART, "a lid", null, List.of(), USER, CHAT, 2);

        verify(model3dServiceClient).create(Model3dKind.PART, "a lid", null, null, "ada", null);
    }

    private void refused(String prompt, Integer sizeMm, Model3dErrorCode errorCode) {
        assertThatThrownBy(() -> model3dGenerationService.start(Model3dKind.SCULPT, prompt, sizeMm, List.of(), USER, CHAT))
                .isInstanceOfSatisfying(Model3dGenerationException.class,
                        exception -> org.assertj.core.api.Assertions.assertThat(exception.getErrorCode()).isEqualTo(errorCode));
    }
}
