package com.solesonic.service.model3d;

import com.solesonic.exception.model3d.Model3dGenerationException;
import com.solesonic.model.a2a.A2AModel3dOrder;
import com.solesonic.model.chat.history.ChatMessage;
import com.solesonic.model.model3d.Generated3dModelSummary;
import com.solesonic.model.model3d.Model3dKind;
import com.solesonic.service.chat.ChatMessageService;
import com.solesonic.service.chat.events.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * Starts the 3D model that a user approved with the 3D printing expert, as {@code generate_3d_model} does for the chat
 * model, and saves the reply it is shown on: a delegated turn has no chat memory advisor to do that.
 */
@Service
public class Model3dOrderService {
    private static final Logger log = LoggerFactory.getLogger(Model3dOrderService.class);

    static final String PART_STARTED = "I've started on it. It takes a few minutes and will appear here with its files. "
            + "Compare the finished measurements with yours before you print it.";
    static final String SCULPT_STARTED = "I've started on it. It takes a few minutes and will appear here with its files. "
            + "Sides that the picture doesn't show are guessed, so have a look at it from all around before you print it.";
    static final String NOT_STARTED = "The 3D model could not be started. Please try again.";

    /**
     * @param started whether the model is being made
     */
    public record Result(boolean started, String reply) {
    }

    private final Model3dGenerationService model3dGenerationService;
    private final Generated3dModelService generated3dModelService;
    private final NotificationService notificationService;
    private final ChatMessageService chatMessageService;

    public Model3dOrderService(Model3dGenerationService model3dGenerationService,
                               Generated3dModelService generated3dModelService,
                               NotificationService notificationService,
                               ChatMessageService chatMessageService) {
        this.model3dGenerationService = model3dGenerationService;
        this.generated3dModelService = generated3dModelService;
        this.notificationService = notificationService;
        this.chatMessageService = chatMessageService;
    }

    /**
     * Blocking.
     */
    public Result start(UUID chatId, UUID userId, A2AModel3dOrder order) {
        Result result = generate(chatId, userId, order);

        ChatMessage chatMessage = new ChatMessage();
        chatMessage.setChatId(chatId);
        chatMessage.setMessageType(MessageType.ASSISTANT);
        chatMessage.setMessage(result.reply());

        UUID chatMessageId = chatMessageService.save(chatMessage).getId();

        if (result.started()) {
            generated3dModelService.bind(chatId, chatMessageId);
        }

        return result;
    }

    private Result generate(UUID chatId, UUID userId, A2AModel3dOrder order) {
        List<UUID> referenceAttachmentIds = order.attachmentId() == null ? List.of() : List.of(order.attachmentId());

        try {
            Generated3dModelSummary generated3dModelSummary = model3dGenerationService.start(order.kind(), order.prompt(),
                    order.sizeMm(), referenceAttachmentIds, userId, chatId);

            notificationService.emitGenerated3dModel(chatId, generated3dModelSummary);

            return new Result(true, order.kind() == Model3dKind.PART ? PART_STARTED : SCULPT_STARTED);
        } catch (Model3dGenerationException model3dGenerationException) {
            log.warn("The 3D model approved in chat {} was refused: {}", chatId, model3dGenerationException.getErrorCode());

            return new Result(false, model3dGenerationException.getErrorCode().userMessage());
        } catch (RuntimeException runtimeException) {
            log.error("The 3D model approved in chat {} was not started: {}", chatId, runtimeException.getClass().getName());
            log.debug("3D model order failure detail", runtimeException);

            return new Result(false, NOT_STARTED);
        }
    }
}
