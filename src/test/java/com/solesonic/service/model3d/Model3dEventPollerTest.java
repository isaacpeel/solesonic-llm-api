package com.solesonic.service.model3d;

import com.solesonic.exception.model3d.Model3dServiceException;
import com.solesonic.model.push.PushEvent;
import com.solesonic.service.chat.events.NotificationService;
import com.solesonic.service.push.PushNotificationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class Model3dEventPollerTest {

    private final UUID modelId = UUID.randomUUID();
    private final UUID chatId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();

    @Mock
    private Model3dServiceClient model3dServiceClient;

    @Mock
    private Generated3dModelService generated3dModelService;

    @Mock
    private NotificationService notificationService;

    @Mock
    private PushNotificationService pushNotificationService;

    @InjectMocks
    private Model3dEventPoller model3dEventPoller;

    private void waiting(String event, Map<String, Object> model) {
        when(model3dServiceClient.events()).thenReturn(List.of(new Model3dServiceClient.Event(7, event, modelId, chatId, userId, model)));
    }

    @Test
    void aFinishedModelIsCollectedThenShownAndPushed() {
        Map<String, Object> model = Map.of("status", "completed");
        waiting(Model3dEventPoller.ENDED, model);

        model3dEventPoller.poll();

        InOrder order = inOrder(model3dServiceClient, notificationService, pushNotificationService);
        order.verify(model3dServiceClient).deleteEvent(7);
        order.verify(notificationService).emitGenerated3dModel(chatId, model);
        order.verify(pushNotificationService).push(userId, new PushEvent.Model3dReady(chatId, modelId));
    }

    @Test
    void aFailedModelIsShownWithoutAPush() {
        Map<String, Object> model = Map.of("status", "failed");
        waiting(Model3dEventPoller.ENDED, model);

        model3dEventPoller.poll();

        verify(notificationService).emitGenerated3dModel(chatId, model);
        verifyNoInteractions(pushNotificationService);
    }

    @Test
    void aDeletedModelLeavesItsMessage() {
        waiting(Model3dEventPoller.DELETED, null);

        model3dEventPoller.poll();

        verify(generated3dModelService).forget(modelId);
        verify(model3dServiceClient).deleteEvent(7);
        verifyNoInteractions(notificationService);
    }

    @Test
    void nobodyIsToldBeforeTheEventIsCollected() {
        waiting(Model3dEventPoller.ENDED, Map.of("status", "completed"));
        doThrow(new Model3dServiceException("down", null, null)).when(model3dServiceClient).deleteEvent(7);

        model3dEventPoller.poll();

        verifyNoInteractions(notificationService, pushNotificationService);
    }
}
