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
    private final A2AModel3dOrder order = new A2AModel3dOrder(Model3dKind.SCULPT, "The dog", 60, pictureId);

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
        when(model3dGenerationService.start(Model3dKind.SCULPT, "The dog", 60, List.of(pictureId), userId, chatId)).thenReturn(summary);

        assertThat(model3dOrderService.start(chatId, userId, order))
                .isEqualTo(new Model3dOrderService.Result(true, Model3dOrderService.SCULPT_STARTED));

        verify(notificationService).emitGenerated3dModel(chatId, summary);
        verify(generated3dModelService).bind(chatId, messageId);
    }

    @Test
    void aRefusedOrderSaysWhy() {
        when(model3dGenerationService.start(any(), any(), any(), any(), any(), any()))
                .thenThrow(new Model3dGenerationException(Model3dErrorCode.RATE_LIMITED));

        assertThat(model3dOrderService.start(chatId, userId, order))
                .isEqualTo(new Model3dOrderService.Result(false, Model3dErrorCode.RATE_LIMITED.userMessage()));

        verify(generated3dModelService, never()).bind(any(), any());
    }
}
