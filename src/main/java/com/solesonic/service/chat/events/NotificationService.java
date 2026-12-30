package com.solesonic.service.chat.events;

import com.solesonic.model.chat.TurnErrorCode;
import com.solesonic.model.chat.attachment.ChatAttachmentEvent;
import com.solesonic.model.chat.history.ChatMessage;
import com.solesonic.model.image.GeneratedImageSummary;
import com.solesonic.model.model3d.Generated3dModelSummary;
import com.solesonic.model.pipeline.PipelineRunSummary;
import com.solesonic.model.video.GeneratedVideoSummary;
import com.solesonic.service.chat.ChatMessageService;
import io.modelcontextprotocol.spec.McpSchema;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.TextPart;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class NotificationService {
    public static final String OCCURRED_AT = "occurredAt";
    public static final String TRACE_ID = "traceId";
    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);
    public static final String CHAT_ID = "chatId";
    public static final String PROGRESS = "progress";
    public static final String ATTACHMENT = "attachment";
    public static final String IMAGE = "image";
    public static final String VIDEO = "video";
    public static final String MODEL_3D = "model3d";
    public static final String PIPELINE = "pipeline";

    private final JsonMapper jsonMapper;
    private final ChatMessageService chatMessageService;
    private final SideChannelPublisher sideChannelPublisher;

    public NotificationService(JsonMapper jsonMapper,
                               ChatMessageService chatMessageService,
                               SideChannelPublisher sideChannelPublisher) {
        this.jsonMapper = jsonMapper;
        this.chatMessageService = chatMessageService;
        this.sideChannelPublisher = sideChannelPublisher;
    }

    public void emitProgress(UUID chatId, NotificationEventMessage notificationEventMessage) {
        Map<String, Object> progressJson = jsonMapper.convertValue(notificationEventMessage, new TypeReference<>() {
        });

        progressJson.put(CHAT_ID, chatId.toString());

        String notificationMessage = notificationEventMessage.message();

        ChatMessage chatMessage = new ChatMessage();
        chatMessage.setChatId(chatId);
        chatMessage.setMessageType(MessageType.SYSTEM);
        chatMessage.setMessage(notificationMessage);
        chatMessage.setProgressData(progressJson);
        chatMessageService.save(chatMessage);

        sideChannelPublisher.publish(chatId, PROGRESS, progressJson)
                .subscribe(subscriberCount -> log.debug("Emitted progress event to {} subscribers for chat {}", subscriberCount, chatId));
    }
    /**
     * Closes the vision pass for one attachment, on a distinct event name so the frontend routes it
     * as state rather than as another step of user-facing progress text.
     * <p>
     * Unlike {@link #emitProgress}, this writes no {@code SYSTEM} chat message: the durable half of
     * the signal is {@code chat_attachment.vision_description} — read back through
     * {@code ChatAttachmentSummary.described} — so persisting a row per image here would only grow
     * history with something the client already filters out.
     */
    public void emitAttachment(UUID chatId, ChatAttachmentEvent chatAttachmentEvent) {
        log.debug("Emitting attachment event for chat {}: {}", chatId, chatAttachmentEvent);

        sideChannelPublisher.publish(chatId, ATTACHMENT, chatAttachmentEvent)
                .subscribe(subscriberCount ->
                        log.debug("Emitted attachment event to {} subscribers for chat {}", subscriberCount, chatId));
    }

    /**
     * Announces an image generated during this turn, on its own event name so the frontend renders
     * it rather than routing it through progress and printing the JSON as step text.
     * <p>
     * Emitted from the tool result, which lands before the model has written a word — so it always
     * reaches the client ahead of the {@code RUN_FINISHED} frame that finalises the assistant bubble.
     * <p>
     * Like {@link #emitAttachment} this writes no {@code SYSTEM} chat message: the durable half of
     * the signal is the {@code generated_image} row, replayed onto the assistant message by
     * {@code ChatService}.
     */
    public void emitGeneratedImage(UUID chatId, GeneratedImageSummary generatedImageSummary) {
        log.info("Emitting generated image {} for chat {}", generatedImageSummary.imageId(), chatId);

        sideChannelPublisher.publish(chatId, IMAGE, generatedImageSummary)
                .subscribe(subscriberCount ->
                        log.debug("Emitted image event to {} subscribers for chat {}", subscriberCount, chatId));
    }

    /**
     * A video's state changed: accepted mid-turn, finished or failed. The durable half is the
     * {@code generated_video} row, replayed onto the assistant message by {@code ChatService}; this only
     * reaches a client that has the chat open, and the client also polls a pending video's status.
     */
    public void emitGeneratedVideo(UUID chatId, GeneratedVideoSummary generatedVideoSummary) {
        log.info("Emitting video {} ({}) for chat {}", generatedVideoSummary.videoId(), generatedVideoSummary.status().value(), chatId);

        sideChannelPublisher.publish(chatId, VIDEO, generatedVideoSummary)
                .subscribe(subscriberCount ->
                        log.debug("Emitted video event to {} subscribers for chat {}", subscriberCount, chatId));
    }

    /**
     * A 3D model's state changed: accepted mid-turn, finished or failed. Durable and polled as a video is.
     */
    public void emitGenerated3dModel(UUID chatId, Generated3dModelSummary generated3dModelSummary) {
        log.info("Emitting 3D model {} ({}) for chat {}", generated3dModelSummary.modelId(), generated3dModelSummary.status().value(), chatId);

        sideChannelPublisher.publish(chatId, MODEL_3D, generated3dModelSummary)
                .subscribe(subscriberCount ->
                        log.debug("Emitted 3D model event to {} subscribers for chat {}", subscriberCount, chatId));
    }

    /**
     * A deploy run was started or reported on. Durable as a video is; the client polls it from here on.
     */
    public void emitPipelineRun(UUID chatId, PipelineRunSummary pipelineRunSummary) {
        log.info("Emitting run {} of {} ({}) for chat {}", pipelineRunSummary.run(), pipelineRunSummary.name(), pipelineRunSummary.state(), chatId);

        sideChannelPublisher.publish(chatId, PIPELINE, pipelineRunSummary)
                .subscribe(subscriberCount ->
                        log.debug("Emitted pipeline event to {} subscribers for chat {}", subscriberCount, chatId));
    }

    public void emitProgress(UUID chatId, Message a2aMessage) {
        log.debug("Emitting a2a notification.");

        String messageText = a2aMessage.parts().stream()
                .filter(part -> part instanceof TextPart)
                .map(part -> ((TextPart) part).text())
                .collect(Collectors.joining());

        log.debug("Emitted a2a progress for chat id {} with message: {}", chatId, messageText);

        String progressToken = a2aMessage.messageId();

        NotificationEventMessage notificationEventMessage = new NotificationEventMessage(progressToken, messageText, null, null);
        emitProgress(chatId, notificationEventMessage);
    }

    public void emitProgress(UUID chatId, McpSchema.ProgressNotification progressNotification) {
        log.info("Emitting mcp progress for chat id {} with message: {}", chatId, progressNotification.message());

        String message = progressNotification.message();
        String progress = progressNotification.progress().toString();
        String total = progressNotification.total() != null ? progressNotification.total().toString() : null;
        String progressToken = progressNotification.progressToken().toString();

        NotificationEventMessage notificationEventMessage = new NotificationEventMessage(progressToken, message, progress, total);
        emitProgress(chatId, notificationEventMessage);
    }

    /**
     * Records a failed turn in history and returns the failure payload for the caller to publish.
     * <p>
     * Deliberately not published over pub/sub like the other notifications: that path reaches the
     * durable stream a hop later than the caller's own {@code RUN_ERROR}, so the frame would land
     * after the terminal frame, where no client reads.
     * <p>
     * Carries the same {@code code} the caller's own {@code RUN_ERROR} carries, so a client reading
     * either frame branches on the same value, and {@code occurredAt} (ISO-8601 UTC), the server's own
     * time of the failure, which the client hands to the log agent when the user asks what happened.
     *
     * @param traceId the failed turn's trace, carried as {@code traceId}, or null to leave the key out
     */
    public Map<String, Object> recordFailure(UUID chatId, String message, TurnErrorCode code, @Nullable String traceId) {
        log.warn("Recording failure notification for chat id {} with message: {}", chatId, message);

        Map<String, Object> errorData = new HashMap<>();
        errorData.put(CHAT_ID, chatId.toString());
        errorData.put("message", message);
        errorData.put("code", code.wireValue());
        errorData.put(OCCURRED_AT, Instant.now().truncatedTo(ChronoUnit.MILLIS).toString());

        if (traceId != null) {
            errorData.put(TRACE_ID, traceId);
        }

        ChatMessage chatMessage = new ChatMessage();
        chatMessage.setChatId(chatId);
        chatMessage.setMessageType(MessageType.SYSTEM);
        chatMessage.setMessage(message);
        chatMessage.setProgressData(errorData);
        chatMessageService.save(chatMessage);

        return errorData;
    }
}
