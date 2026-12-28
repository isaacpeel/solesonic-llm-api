package com.solesonic.service.model3d;

import com.solesonic.exception.model3d.Model3dGenerationException;
import com.solesonic.model.chat.attachment.ChatAttachment;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.model3d.Generated3dModel;
import com.solesonic.model.model3d.Model3dErrorCode;
import com.solesonic.model.model3d.Model3dFormat;
import com.solesonic.model.model3d.Model3dKind;
import com.solesonic.service.chat.attachment.ChatAttachmentService;
import com.solesonic.service.image.ReferenceImageResolver;
import com.solesonic.service.llm.UserLlmKeyService;
import com.solesonic.service.user.UserProfileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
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
    @Mock
    private ChatAttachmentService chatAttachmentService;
    @TempDir
    private Path tempDir;

    private Model3dGenerationService model3dGenerationService;

    @BeforeEach
    void setUp() {
        model3dGenerationService = new Model3dGenerationService(model3dServiceClient, generated3dModelService, referenceImageResolver,
                userProfileService, userLlmKeyService, chatAttachmentService, 1);
        lenient().when(userProfileService.username(USER)).thenReturn(Optional.of("ada"));
    }

    @Test
    void sendsEveryAttachedPictureAndTheSizeOfASculptOnTheUsersOwnKey() {
        LlmApiKey llmApiKey = new LlmApiKey("sk-ada");
        when(userLlmKeyService.requireKey(USER)).thenReturn(llmApiKey);
        ChatAttachment front = picture(1);
        ChatAttachment back = picture(2);
        List<UUID> pictureIds = List.of(front.getId(), back.getId());
        UUID uploadId = UUID.randomUUID();
        Model3dServiceClient.ProviderModel providerModel = new Model3dServiceClient.ProviderModel(UUID.randomUUID(), "queued", 0, null, null, null);
        when(referenceImageResolver.usableAttachments(USER, pictureIds)).thenReturn(List.of(front, back));
        when(model3dServiceClient.uploadPictures(Model3dKind.SCULPT, List.of(front.getFileData(), back.getFileData())))
                .thenReturn(new Model3dServiceClient.Pictures(uploadId, 1));
        when(model3dServiceClient.create(Model3dKind.SCULPT, "a dragon", 120, uploadId, "ada", llmApiKey)).thenReturn(providerModel);
        when(generated3dModelService.create(USER, CHAT, Model3dKind.SCULPT, "a dragon", providerModel, pictureIds))
                .thenReturn(new Generated3dModel());

        Model3dGenerationService.Started started = model3dGenerationService.start(Model3dKind.SCULPT, " a dragon ", 120, pictureIds, USER, CHAT);

        verify(generated3dModelService).summary(any());
        assertThat(started.picturesLeftOut()).startsWith("1 of the 2 pictures is used");
    }

    @Test
    void refusedPicturesAreNeverOrdered() {
        ChatAttachment dog = picture(1);
        when(referenceImageResolver.usableAttachments(USER, List.of(dog.getId()))).thenReturn(List.of(dog));
        when(model3dServiceClient.uploadPictures(any(), any())).thenThrow(new Model3dGenerationException(Model3dErrorCode.DIFFERENT_OBJECTS));

        assertThatThrownBy(() -> model3dGenerationService.start(Model3dKind.SCULPT, "a dog", null, List.of(dog.getId()), USER, CHAT))
                .isInstanceOf(Model3dGenerationException.class);

        verify(model3dServiceClient, never()).create(any(), any(), any(), any(), any(), any());
    }

    private static ChatAttachment picture(int content) {
        ChatAttachment attachment = new ChatAttachment();
        attachment.setId(UUID.randomUUID());
        attachment.setFileData(new byte[]{(byte) content});

        return attachment;
    }

    @Test
    void refusesABlankPromptABadSizeAndASecondModelAtOnce() {
        refused(" ", 80, Model3dErrorCode.INVALID_PROMPT);
        refused("a dragon", 9, Model3dErrorCode.INVALID_SIZE);
        refused("a dragon", 1001, Model3dErrorCode.INVALID_SIZE);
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

    @Test
    void aChangeSendsTheEarlierModelAsCadOr3mfAndKeepsItsKind() throws Exception {
        LlmApiKey llmApiKey = new LlmApiKey("sk-ada");
        when(userLlmKeyService.requireKey(USER)).thenReturn(llmApiKey);

        for (Model3dKind kind : Model3dKind.values()) {
            Model3dFormat format = kind == Model3dKind.PART ? Model3dFormat.STEP : Model3dFormat.THREE_MF;
            UUID modelId = UUID.randomUUID();
            UUID sourceId = UUID.randomUUID();
            Path file = Files.writeString(tempDir.resolve(modelId + "." + format.value()), kind.value());
            Generated3dModel earlier = new Generated3dModel();
            earlier.setKind(kind);
            when(generated3dModelService.completed(modelId, USER)).thenReturn(Optional.of(earlier));
            when(generated3dModelService.filePath(modelId, format)).thenReturn(file);
            when(model3dServiceClient.upload(Files.readAllBytes(file), format)).thenReturn(sourceId);

            model3dGenerationService.startEdit(" Remove the cord ", modelId, null, List.of(), USER, CHAT);

            verify(model3dServiceClient).createEdit("Remove the cord", sourceId, null, "ada", llmApiKey);
            verify(generated3dModelService).createEdit(USER, CHAT, kind, "Remove the cord", null, List.of(), modelId, null);
        }
    }

    @Test
    void aChangeCanStartFromAnUploadedFile() {
        ChatAttachment upload = new ChatAttachment();
        upload.setId(UUID.randomUUID());
        upload.setContentType("model/stl");
        upload.setFileData(new byte[]{1, 2});
        when(chatAttachmentService.attachments(USER, Set.of(upload.getId()))).thenReturn(List.of(upload));

        model3dGenerationService.startEdit("Remove the cord", null, upload.getId(), List.of(), USER, CHAT);

        verify(model3dServiceClient).upload(upload.getFileData(), Model3dFormat.STL);
        verify(generated3dModelService).createEdit(USER, CHAT, Model3dKind.SCULPT, "Remove the cord", null, List.of(), null, upload.getId());
    }

    @Test
    void aChangeToSomethingThatIsNoModelOfTheUsersCostsNothing() {
        UUID id = UUID.randomUUID();
        ChatAttachment picture = new ChatAttachment();
        picture.setContentType("image/png");
        when(chatAttachmentService.attachments(USER, Set.of(id))).thenReturn(List.of(picture));

        refusedEdit(id, null, Model3dErrorCode.INVALID_SOURCE_MODEL);
        refusedEdit(null, id, Model3dErrorCode.INVALID_SOURCE_MODEL);
        when(generated3dModelService.countPendingForUser(USER)).thenReturn(1L);
        refusedEdit(id, null, Model3dErrorCode.RATE_LIMITED);

        verifyNoInteractions(model3dServiceClient);
    }

    private void refusedEdit(UUID modelId, UUID attachmentId, Model3dErrorCode errorCode) {
        assertThatThrownBy(() -> model3dGenerationService.startEdit("Remove the cord", modelId, attachmentId, List.of(), USER, CHAT))
                .isInstanceOfSatisfying(Model3dGenerationException.class,
                        exception -> assertThat(exception.getErrorCode()).isEqualTo(errorCode));
    }

    private void refused(String prompt, Integer sizeMm, Model3dErrorCode errorCode) {
        assertThatThrownBy(() -> model3dGenerationService.start(Model3dKind.SCULPT, prompt, sizeMm, List.of(), USER, CHAT))
                .isInstanceOfSatisfying(Model3dGenerationException.class,
                        exception -> assertThat(exception.getErrorCode()).isEqualTo(errorCode));
    }
}
