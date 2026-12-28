package com.solesonic.service.model3d;

import com.solesonic.exception.model3d.Model3dGenerationException;
import com.solesonic.model.a2a.A2AModel3dOrder;
import com.solesonic.model.chat.history.ChatMessage;
import com.solesonic.model.model3d.Generated3dModelSummary;
import com.solesonic.model.model3d.Model3dErrorCode;
import com.solesonic.model.model3d.Model3dKind;
import com.solesonic.service.chat.ChatMessageService;
import com.solesonic.service.chat.events.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class Model3dOrderServiceTest {

    private final UUID chatId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID pictureId = UUID.randomUUID();
    private final UUID messageId = UUID.randomUUID();
    private final A2AModel3dOrder order = new A2AModel3dOrder(Model3dKind.SCULPT,
            List.of(new A2AModel3dOrder.Piece("Dog", "The dog")), 60, List.of(pictureId));
    private final A2AModel3dOrder box = new A2AModel3dOrder(Model3dKind.PART,
            List.of(new A2AModel3dOrder.Piece("Box", "Box: open"), new A2AModel3dOrder.Piece("Lid", "Lid: flat")), null, List.of());

    @Mock
    private Model3dGenerationService model3dGenerationService;

    @Mock
    private Generated3dModelService generated3dModelService;

    @Mock
    private NotificationService notificationService;

    @Mock
    private ChatMessageService chatMessageService;

    @InjectMocks
    private Model3dOrderService model3dOrderService;

    @BeforeEach
    void setUp() {
        when(chatMessageService.save(any())).thenAnswer(call -> {
            ChatMessage chatMessage = call.getArgument(0);
            chatMessage.setId(messageId);
            return chatMessage;
        });
    }

    @Test
    void anOrderedModelIsShownAndBoundToTheReply() {
        Generated3dModelSummary summary = mock(Generated3dModelSummary.class);
        when(model3dGenerationService.startPiece(Model3dKind.SCULPT, "The dog", 60, List.of(pictureId), userId, chatId, 0)).thenReturn(started(summary, 1, 1));

        assertThat(model3dOrderService.start(chatId, userId, order))
                .isEqualTo(new Model3dOrderService.Result(true, Model3dOrderService.SCULPT_STARTED));

        verify(notificationService).emitGenerated3dModel(chatId, summary);
        verify(generated3dModelService).bind(chatId, messageId);
    }

    @Test
    void aChangeStartsFromTheModelItNames() {
        UUID sourceId = UUID.randomUUID();
        Generated3dModelSummary summary = mock(Generated3dModelSummary.class);
        when(model3dGenerationService.startEdit("Remove the cord", sourceId, null, List.of(pictureId), userId, chatId)).thenReturn(started(summary, 1, 1));

        assertThat(model3dOrderService.start(chatId, userId, new A2AModel3dOrder(null,
                List.of(new A2AModel3dOrder.Piece("Rest", "Remove the cord")), null, List.of(pictureId), sourceId, null)))
                .isEqualTo(new Model3dOrderService.Result(true, Model3dOrderService.EDIT_STARTED));

        verify(notificationService).emitGenerated3dModel(chatId, summary);
        verify(generated3dModelService).bind(chatId, messageId);
    }

    @Test
    void everyPieceOfADesignIsStartedAndShown() {
        Generated3dModelSummary boxSummary = mock(Generated3dModelSummary.class);
        Generated3dModelSummary lidSummary = mock(Generated3dModelSummary.class);
        when(model3dGenerationService.startPiece(Model3dKind.PART, "Box: open", null, List.of(), userId, chatId, 0)).thenReturn(started(boxSummary, 1, 1));
        when(model3dGenerationService.startPiece(Model3dKind.PART, "Lid: flat", null, List.of(), userId, chatId, 1)).thenReturn(started(lidSummary, 1, 1));

        assertThat(model3dOrderService.start(chatId, userId, box))
                .isEqualTo(new Model3dOrderService.Result(true, Model3dOrderService.PIECES_STARTED.formatted(2, "1. Box\n2. Lid")));

        verify(notificationService).emitGenerated3dModel(chatId, boxSummary);
        verify(notificationService).emitGenerated3dModel(chatId, lidSummary);
        verify(generated3dModelService).bind(chatId, messageId);
    }

    @Test
    void aPieceThatCouldNotBeStartedIsNamedAndTheOthersAreKept() {
        when(model3dGenerationService.startPiece(Model3dKind.PART, "Box: open", null, List.of(), userId, chatId, 0))
                .thenReturn(started(mock(Generated3dModelSummary.class), 0, 0));
        when(model3dGenerationService.startPiece(Model3dKind.PART, "Lid: flat", null, List.of(), userId, chatId, 1))
                .thenThrow(new Model3dGenerationException(Model3dErrorCode.BACKEND_UNAVAILABLE));

        Model3dOrderService.Result result = model3dOrderService.start(chatId, userId, box);

        assertThat(result.started()).isTrue();
        assertThat(result.reply()).startsWith(Model3dOrderService.PIECES_STARTED.formatted(1, "1. Box"))
                .endsWith(Model3dOrderService.PIECES_NOT_STARTED.formatted("1. Lid", Model3dErrorCode.BACKEND_UNAVAILABLE.userMessage()));
        verify(generated3dModelService).bind(chatId, messageId);
    }

    @Test
    void theReplySaysWhenNotEveryPictureIsUsed() {
        when(model3dGenerationService.startPiece(any(), any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(started(mock(Generated3dModelSummary.class), 3, 1));

        assertThat(model3dOrderService.start(chatId, userId, order).reply())
                .startsWith(Model3dOrderService.SCULPT_STARTED).contains("1 of the 3 pictures is used");
    }

    private static Model3dGenerationService.Started started(Generated3dModelSummary summary, int attachedPictures, int usedPictures) {
        return new Model3dGenerationService.Started(summary, attachedPictures, usedPictures);
    }

    @Test
    void aRefusedOrderSaysWhy() {
        when(model3dGenerationService.startPiece(any(), any(), any(), any(), any(), any(), anyInt()))
                .thenThrow(new Model3dGenerationException(Model3dErrorCode.RATE_LIMITED));

        assertThat(model3dOrderService.start(chatId, userId, order))
                .isEqualTo(new Model3dOrderService.Result(false, Model3dErrorCode.RATE_LIMITED.userMessage()));

        verify(generated3dModelService, never()).bind(any(), any());
    }
}
