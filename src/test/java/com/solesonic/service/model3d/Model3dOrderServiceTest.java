package com.solesonic.service.model3d;

import com.solesonic.exception.model3d.Model3dServiceException;
import com.solesonic.model.a2a.A2AModel3dOrder;
import com.solesonic.model.chat.attachment.ChatAttachment;
import com.solesonic.model.chat.history.ChatMessage;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.service.chat.ChatMessageService;
import com.solesonic.service.chat.attachment.ChatAttachmentService;
import com.solesonic.service.chat.events.NotificationService;
import com.solesonic.service.image.ReferenceImageResolver;
import com.solesonic.service.llm.UserLlmKeyService;
import com.solesonic.service.user.UserProfileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class Model3dOrderServiceTest {

    private final UUID chatId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID messageId = UUID.randomUUID();
    private final UUID orderId = UUID.randomUUID();
    private final Model3dServiceClient.Piece box = new Model3dServiceClient.Piece(UUID.randomUUID(), "solesonic-3d-part");
    private final Model3dServiceClient.Piece lid = new Model3dServiceClient.Piece(UUID.randomUUID(), "solesonic-3d-part");
    private final Map<String, Object> design = Map.of("kind", "part", "pieces", List.of(Map.of("name", "Box"), Map.of("name", "Lid")));
    private final A2AModel3dOrder order = new A2AModel3dOrder(design, List.of(), null);
    private final LlmApiKey llmApiKey = mock(LlmApiKey.class);

    @Mock
    private Model3dServiceClient model3dServiceClient;

    @Mock
    private Generated3dModelService generated3dModelService;

    @Mock
    private NotificationService notificationService;

    @Mock
    private ChatMessageService chatMessageService;

    @Mock
    private ChatAttachmentService chatAttachmentService;

    @Mock
    private ReferenceImageResolver referenceImageResolver;

    @Mock
    private UserProfileService userProfileService;

    @Mock
    private UserLlmKeyService userLlmKeyService;

    @InjectMocks
    private Model3dOrderService model3dOrderService;

    @BeforeEach
    void setUp() {
        when(chatMessageService.save(any())).thenAnswer(call -> {
            ChatMessage chatMessage = call.getArgument(0);
            chatMessage.setId(messageId);
            return chatMessage;
        });
        lenient().when(userLlmKeyService.requireKey(userId)).thenReturn(llmApiKey);
        lenient().when(userProfileService.username(userId)).thenReturn(Optional.of("ada"));
        lenient().when(model3dServiceClient.order(any())).thenReturn(new Model3dServiceClient.Order(orderId, List.of(box, lid)));
    }

    @Test
    void everyPieceIsStartedOnTheUsersKeyThenShownAndBoundToTheServicesReply() {
        List<UUID> started = List.of(box.modelId(), lid.modelId());
        Map<String, Object> summary = Map.of("modelId", box.modelId().toString());
        when(model3dServiceClient.orderState(orderId)).thenReturn(new Model3dServiceClient.OrderState(started, "On it."));
        when(generated3dModelService.summariesOf(started)).thenReturn(List.of(summary));

        assertThat(model3dOrderService.start(chatId, userId, order)).isEqualTo(new Model3dOrderService.Result(true, "On it."));

        verify(model3dServiceClient).order(new Model3dServiceClient.OrderRequest(userId, "ada", chatId, design, List.of()));
        verify(model3dServiceClient).start(box, "ada", llmApiKey);
        verify(model3dServiceClient).start(lid, "ada", llmApiKey);
        verify(generated3dModelService).record(userId, chatId, started);
        verify(notificationService).emitGenerated3dModel(chatId, summary);
        verify(generated3dModelService).bind(chatId, messageId);
    }

    @Test
    void theFilesItNamesGoAlong() {
        UUID pictureId = UUID.randomUUID();
        UUID sourceId = UUID.randomUUID();
        ChatAttachment picture = attachment(pictureId, "image/png");
        ChatAttachment source = attachment(sourceId, "model/stl");
        when(referenceImageResolver.usableAttachments(userId, List.of(pictureId))).thenReturn(List.of(picture));
        when(chatAttachmentService.attachments(userId, Set.of(sourceId))).thenReturn(List.of(source));
        when(model3dServiceClient.orderState(orderId)).thenReturn(new Model3dServiceClient.OrderState(List.of(), "No."));

        model3dOrderService.start(chatId, userId, new A2AModel3dOrder(design, List.of(pictureId), sourceId));

        ArgumentCaptor<Model3dServiceClient.OrderRequest> request = ArgumentCaptor.forClass(Model3dServiceClient.OrderRequest.class);
        verify(model3dServiceClient).order(request.capture());
        assertThat(request.getValue().attachments()).extracting(Model3dServiceClient.Attachment::id, Model3dServiceClient.Attachment::contentType)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(pictureId, "image/png"), org.assertj.core.groups.Tuple.tuple(sourceId, "model/stl"));
    }

    @Test
    void aRefusedOrderSaysWhyAndNothingIsStarted() {
        when(model3dServiceClient.order(any())).thenThrow(new Model3dServiceException("400", "Those pictures show different objects.", null));

        assertThat(model3dOrderService.start(chatId, userId, order))
                .isEqualTo(new Model3dOrderService.Result(false, "Those pictures show different objects."));

        verify(model3dServiceClient, never()).start(any(), any(), any());
        verify(generated3dModelService, never()).bind(any(), any());
    }

    @Test
    void aPieceThatCannotBeStartedStopsTheRest() {
        doThrow(new Model3dServiceException("402", null, null)).when(model3dServiceClient).start(eq(box), any(), any());
        when(model3dServiceClient.orderState(orderId)).thenReturn(new Model3dServiceClient.OrderState(List.of(), "Not started."));

        assertThat(model3dOrderService.start(chatId, userId, order)).isEqualTo(new Model3dOrderService.Result(false, "Not started."));

        verify(model3dServiceClient, never()).start(eq(lid), any(), any());
    }

    @Test
    void piecesThatWereStartedAreKeptWhenTheServiceCannotSayMore() {
        when(model3dServiceClient.orderState(orderId)).thenThrow(new Model3dServiceException("down", null, null));

        assertThat(model3dOrderService.start(chatId, userId, order)).isEqualTo(new Model3dOrderService.Result(true, Model3dOrderService.STARTED));

        verify(generated3dModelService).record(userId, chatId, List.of(box.modelId(), lid.modelId()));
    }

    @Test
    void anUnexpectedFailureIsAPlainNo() {
        when(userLlmKeyService.requireKey(userId)).thenThrow(new IllegalStateException("no key"));

        assertThat(model3dOrderService.start(chatId, userId, order)).isEqualTo(new Model3dOrderService.Result(false, Model3dOrderService.NOT_STARTED));
    }

    private static ChatAttachment attachment(UUID id, String contentType) {
        ChatAttachment chatAttachment = new ChatAttachment();
        chatAttachment.setId(id);
        chatAttachment.setContentType(contentType);
        chatAttachment.setFileData(new byte[]{1});
        return chatAttachment;
    }
}
