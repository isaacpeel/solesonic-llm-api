package com.solesonic.service.model3d;

import com.solesonic.exception.model3d.Model3dServiceException;
import com.solesonic.model.push.PushEvent;
import com.solesonic.service.chat.events.NotificationService;
import com.solesonic.service.push.PushNotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Collects what solesonic-3d-generation has to tell a chat. A model that ended is shown on the chat's side channel, and its owner gets a push
 * when it succeeded and they are not looking. A model that was deleted leaves its message.
 * <p>
 * The service keeps each event until it is collected, so a restart on either side loses nothing.
 */
@Component
public class Model3dEventPoller {
    private static final Logger log = LoggerFactory.getLogger(Model3dEventPoller.class);

    static final String ENDED = "ended";
    static final String DELETED = "deleted";
    private static final String COMPLETED = "completed";

    private final Model3dServiceClient model3dServiceClient;
    private final Generated3dModelService generated3dModelService;
    private final NotificationService notificationService;
    private final PushNotificationService pushNotificationService;

    public Model3dEventPoller(Model3dServiceClient model3dServiceClient,
                              Generated3dModelService generated3dModelService,
                              NotificationService notificationService,
                              PushNotificationService pushNotificationService) {
        this.model3dServiceClient = model3dServiceClient;
        this.generated3dModelService = generated3dModelService;
        this.notificationService = notificationService;
        this.pushNotificationService = pushNotificationService;
    }

    @Scheduled(fixedDelayString = "${solesonic.llm.model3d.poll-interval}", initialDelayString = "${solesonic.llm.model3d.poll-interval}")
    public void poll() {
        try {
            model3dServiceClient.events().forEach(this::handle);
        } catch (Model3dServiceException model3dServiceException) {
            log.warn("3D model events were not collected; trying again on the next pass: {}", model3dServiceException.getMessage());
        }
    }

    private void handle(Model3dServiceClient.Event event) {
        if (DELETED.equals(event.event())) {
            generated3dModelService.forget(event.modelId());
        }

        //Before anyone is told, so that nobody is told twice. The client polls a pending model anyway.
        model3dServiceClient.deleteEvent(event.id());

        if (ENDED.equals(event.event()) && event.model() != null) {
            notificationService.emitGenerated3dModel(event.chatId(), event.model());

            if (COMPLETED.equals(event.model().get("status"))) {
                pushNotificationService.push(event.userId(), new PushEvent.Model3dReady(event.chatId(), event.modelId()));
            }
        }
    }
}
