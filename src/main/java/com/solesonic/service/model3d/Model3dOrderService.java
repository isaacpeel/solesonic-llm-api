package com.solesonic.service.model3d;

import com.solesonic.exception.model3d.Model3dGenerationException;
import com.solesonic.model.a2a.A2AModel3dOrder;
import com.solesonic.model.chat.history.ChatMessage;
import com.solesonic.model.model3d.Model3dKind;
import com.solesonic.service.chat.ChatMessageService;
import com.solesonic.service.chat.events.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Starts the design that a user approved with the 3D printing expert, one 3D model for each piece, as
 * {@code generate_3d_model} does for the chat model, and saves the reply it is shown on: a delegated turn has no chat memory advisor to do that.
 */
@Service
public class Model3dOrderService {
    private static final Logger log = LoggerFactory.getLogger(Model3dOrderService.class);

    static final String PART_STARTED = "I've started on it. It takes a few minutes and will appear here with its files. "
            + "Compare the finished measurements with yours before you print it.";
    static final String SCULPT_STARTED = "I've started on it. It takes a few minutes and will appear here with its files. "
            + "Sides that no picture shows are guessed, so have a look at it from all around before you print it.";
    static final String EDIT_STARTED = "I've started on the change. It takes a few minutes, and the changed model will appear here with its files. "
            + "The earlier one stays as it is. Look at it from all around before you print it.";
    static final String PIECES_STARTED = "I've started on %d pieces, one after another. Each takes a few minutes and will appear here "
            + "with its own files, in this order:\n\n%s\n\nCompare the finished measurements with yours, and with each other where pieces "
            + "join, before you print them.";
    static final String PIECES_NOT_STARTED = "These pieces were not started:\n\n%s\n\n%s";
    static final String NOT_STARTED = "The 3D model could not be started. Please try again.";

    /**
     * @param started whether at least one model is being made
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

    /**
     * Stops at the first piece that can't be started. The ones before it are being made, so the reply tells the two apart.
     */
    private Result generate(UUID chatId, UUID userId, A2AModel3dOrder order) {
        List<A2AModel3dOrder.Piece> started = new ArrayList<>();
        String failure = null;
        String picturesLeftOut = null;

        for (A2AModel3dOrder.Piece piece : order.pieces()) {
            Outcome outcome = generate(chatId, userId, order, piece, started.size());
            failure = outcome.failure();

            if (failure != null) {
                break;
            }

            started.add(piece);
            picturesLeftOut = outcome.picturesLeftOut();
        }

        if (started.isEmpty()) {
            return new Result(false, failure);
        }

        if (order.isEdit()) {
            return new Result(true, EDIT_STARTED);
        }

        if (order.pieces().size() == 1) {
            String reply = order.kind() == Model3dKind.PART ? PART_STARTED : SCULPT_STARTED;

            return new Result(true, picturesLeftOut == null ? reply : reply + "\n\n" + picturesLeftOut);
        }

        String reply = PIECES_STARTED.formatted(started.size(), numbered(started));

        if (failure != null) {
            List<A2AModel3dOrder.Piece> notStarted = order.pieces().subList(started.size(), order.pieces().size());
            reply += "\n\n" + PIECES_NOT_STARTED.formatted(numbered(notStarted), failure);
        }

        return new Result(true, reply);
    }

    /**
     * @param failure         why the piece could not be started, for the user, or null when it is being made
     * @param picturesLeftOut what to tell the user about pictures that are not used, or null
     */
    private record Outcome(String failure, String picturesLeftOut) {
    }

    private Outcome generate(UUID chatId, UUID userId, A2AModel3dOrder order, A2AModel3dOrder.Piece piece, int startedPieces) {
        try {
            Model3dGenerationService.Started started = order.isEdit()
                    ? model3dGenerationService.startEdit(piece.prompt(), order.sourceModelId(), order.sourceAttachmentId(),
                            order.attachmentIds(), userId, chatId)
                    : model3dGenerationService.startPiece(order.kind(), piece.prompt(),
                            order.sizeMm(), order.attachmentIds(), userId, chatId, startedPieces);

            notificationService.emitGenerated3dModel(chatId, started.summary());

            return new Outcome(null, started.picturesLeftOut());
        } catch (Model3dGenerationException model3dGenerationException) {
            log.warn("The 3D model approved in chat {} was refused: {}", chatId, model3dGenerationException.getErrorCode());

            return new Outcome(model3dGenerationException.getErrorCode().userMessage(), null);
        } catch (RuntimeException runtimeException) {
            log.error("The 3D model approved in chat {} was not started: {}", chatId, runtimeException.getClass().getName());
            log.debug("3D model order failure detail", runtimeException);

            return new Outcome(NOT_STARTED, null);
        }
    }

    private static String numbered(List<A2AModel3dOrder.Piece> pieces) {
        return IntStream.range(0, pieces.size())
                .mapToObj(index -> "%d. %s".formatted(index + 1, pieces.get(index).name()))
                .collect(Collectors.joining("\n"));
    }
}
