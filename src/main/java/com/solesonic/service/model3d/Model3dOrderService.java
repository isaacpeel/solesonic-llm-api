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
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Has the design made that a user approved with the 3D printing expert, and saves the reply it is shown on: a delegated turn has no
 * chat memory advisor to do that. solesonic-3d-generation checks the design and words the reply; what is done here is what only the chat
 * can do: add its files, and start each piece on the user's own key.
 */
@Service
public class Model3dOrderService {
    private static final Logger log = LoggerFactory.getLogger(Model3dOrderService.class);

    static final String STARTED = "I've started on it. It takes a few minutes and will appear here with its files.";
    static final String NOT_STARTED = "The 3D model could not be started. Please try again.";

    /**
     * @param started whether at least one model is being made
     */
    public record Result(boolean started, String reply) {
    }

    private record Outcome(List<UUID> started, String reply) {
    }

    private final Model3dServiceClient model3dServiceClient;
    private final Generated3dModelService generated3dModelService;
    private final NotificationService notificationService;
    private final ChatMessageService chatMessageService;
    private final ChatAttachmentService chatAttachmentService;
    private final ReferenceImageResolver referenceImageResolver;
    private final UserProfileService userProfileService;
    private final UserLlmKeyService userLlmKeyService;

    public Model3dOrderService(Model3dServiceClient model3dServiceClient,
                               Generated3dModelService generated3dModelService,
                               NotificationService notificationService,
                               ChatMessageService chatMessageService,
                               ChatAttachmentService chatAttachmentService,
                               ReferenceImageResolver referenceImageResolver,
                               UserProfileService userProfileService,
                               UserLlmKeyService userLlmKeyService) {
        this.model3dServiceClient = model3dServiceClient;
        this.generated3dModelService = generated3dModelService;
        this.notificationService = notificationService;
        this.chatMessageService = chatMessageService;
        this.chatAttachmentService = chatAttachmentService;
        this.referenceImageResolver = referenceImageResolver;
        this.userProfileService = userProfileService;
        this.userLlmKeyService = userLlmKeyService;
    }

    /**
     * Blocking.
     */
    public Result start(UUID chatId, UUID userId, A2AModel3dOrder order) {
        Outcome outcome;

        try {
            outcome = place(chatId, userId, order);
        } catch (Model3dServiceException model3dServiceException) {
            log.warn("The 3D model approved in chat {} was refused: {}", chatId, model3dServiceException.getMessage());
            outcome = new Outcome(List.of(), StringUtils.defaultIfBlank(model3dServiceException.getUserMessage(), NOT_STARTED));
        } catch (RuntimeException runtimeException) {
            log.error("The 3D model approved in chat {} was not started: {}", chatId, runtimeException.getClass().getName());
            log.debug("3D model order failure detail", runtimeException);
            outcome = new Outcome(List.of(), NOT_STARTED);
        }

        boolean started = !outcome.started().isEmpty();

        if (started) {
            generated3dModelService.record(userId, chatId, outcome.started());
            generated3dModelService.summariesOf(outcome.started()).forEach(model -> notificationService.emitGenerated3dModel(chatId, model));
        }

        ChatMessage chatMessage = new ChatMessage();
        chatMessage.setChatId(chatId);
        chatMessage.setMessageType(MessageType.ASSISTANT);
        chatMessage.setMessage(outcome.reply());

        UUID chatMessageId = chatMessageService.save(chatMessage).getId();

        if (started) {
            generated3dModelService.bind(chatId, chatMessageId);
        }

        return new Result(started, outcome.reply());
    }

    private Outcome place(UUID chatId, UUID userId, A2AModel3dOrder order) {
        LlmApiKey llmApiKey = userLlmKeyService.requireKey(userId);
        String username = userProfileService.username(userId).filter(StringUtils::isNotBlank).orElse(userId.toString());

        Model3dServiceClient.Order placed = model3dServiceClient.order(new Model3dServiceClient.OrderRequest(
                userId, username, chatId, order.design(), attachments(userId, order)));

        List<UUID> started = startPieces(chatId, placed, username, llmApiKey);

        try {
            //The service's own count: a start whose answer was lost has still been charged and is being made.
            Model3dServiceClient.OrderState orderState = model3dServiceClient.orderState(placed.id());

            return new Outcome(orderState.started(), orderState.reply());
        } catch (Model3dServiceException _) {
            return new Outcome(started, started.isEmpty() ? NOT_STARTED : STARTED);
        }
    }

    /**
     * Stops at the first piece that can't be started: the ones before it are being made, and the reply tells the two apart.
     */
    private List<UUID> startPieces(UUID chatId, Model3dServiceClient.Order placed, String username, LlmApiKey llmApiKey) {
        List<UUID> started = new ArrayList<>();

        for (Model3dServiceClient.Piece piece : placed.pieces()) {
            try {
                model3dServiceClient.start(piece, username, llmApiKey);
            } catch (Model3dServiceException model3dServiceException) {
                log.warn("Piece {} of {} of the design approved in chat {} was not started: {}", started.size() + 1, placed.pieces().size(),
                        chatId, model3dServiceException.getMessage());
                break;
            }

            started.add(piece.modelId());
        }

        return started;
    }

    private List<Model3dServiceClient.Attachment> attachments(UUID userId, A2AModel3dOrder order) {
        List<ChatAttachment> chatAttachments = new ArrayList<>(referenceImageResolver.usableAttachments(userId, order.attachmentIds()));

        if (order.sourceAttachmentId() != null) {
            chatAttachments.addAll(chatAttachmentService.attachments(userId, Set.of(order.sourceAttachmentId())));
        }

        return chatAttachments.stream()
                .map(attachment -> new Model3dServiceClient.Attachment(attachment.getId(), attachment.getContentType(), attachment.getFileData()))
                .toList();
    }
}
