package com.solesonic.tools;

import com.solesonic.model.image.MediaOrientation;
import com.solesonic.exception.llm.LlmKeyMissingException;
import com.solesonic.exception.video.VideoGenerationException;
import com.solesonic.model.video.GeneratedVideoSummary;
import com.solesonic.service.chat.events.NotificationService;
import com.solesonic.service.video.VideoGenerationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.solesonic.mcp.client.IdentityToolCallback.USER_ID;
import static com.solesonic.service.prompt.PromptService.CHAT_ID;
import static com.solesonic.service.prompt.PromptService.REFERENCE_ATTACHMENT_IDS;

/**
 * {@code generate_video}: the chat model deciding to make a video, or the user asking with
 * {@code /generate_video}.
 * <p>
 * A video takes minutes, so this starts the job and returns at once. The chat shows a pending video
 * straight away (the side-channel {@code video} event) and the clip when it is ready; the model is
 * told only that it has started, and that it cannot see it. The first image attached to the message
 * is the video's first frame.
 */
@Component
public class VideoGenerationTool implements LocalTool {
    private static final Logger log = LoggerFactory.getLogger(VideoGenerationTool.class);

    public static final String GENERATE_VIDEO = "generate_video";

    private static final String NO_VIDEO = "The video could not be started. Tell the user it failed and offer to try again.";

    private final VideoGenerationService videoGenerationService;
    private final NotificationService notificationService;

    public VideoGenerationTool(VideoGenerationService videoGenerationService, NotificationService notificationService) {
        this.videoGenerationService = videoGenerationService;
        this.notificationService = notificationService;
    }

    @Tool(name = GENERATE_VIDEO, description = "Generates a short video clip with sound from a text prompt and shows it to the user "
            + "when it is ready (it takes minutes). An image the user attached to this message is animated as the video's "
            + "first frame; never describe it in the prompt. "
            + "If the user names no subject and attached no image, such as only 'make a video' or 'can you make me a video?', "
            + "do not call this and do not invent a subject: reply with one short question asking what it should show. "
            + "In every other case, including 'surprise me', call it straight away and choose any missing detail yourself. "
            + "Never ask when an image is attached (with no action given, ask the tool for gentle, natural movement), or "
            + "about length, style, shape, camera, sound, mood or setting.")
    public String generateVideo(@ToolParam(description = "What the video should show, in the user's own words: the subject, "
                                        + "what happens, and any camera movement or sound they asked for.") String prompt,
                                @ToolParam(required = false, description = "The length the user asked for, in whole seconds. "
                                        + "Leave it out when they did not say; the default is 5. At most 120.") Integer seconds,
                                @ToolParam(required = false, description = "The shape of the video: landscape (a phone held sideways), portrait (held "
                                        + "upright) or square. Use the shape the user asked for. When they did not say, choose landscape, "
                                        + "unless the subject is clearly taller than wide (one standing person, a tower, a poster, a phone "
                                        + "wallpaper, a story or reel): then portrait. Square only for logos, icons and avatars. Never ask the user "
                                        + "about it. An animated image keeps its own shape.") String orientation,
                                ToolContext toolContext) {
        Map<String, Object> context = toolContext.getContext();

        if (!(context.get(USER_ID) instanceof UUID userId)) {
            log.error("generate_video was called with no user in the tool context; nothing started");

            return NO_VIDEO;
        }

        UUID chatId = context.get(CHAT_ID) instanceof UUID chatIdValue ? chatIdValue : null;
        List<UUID> referenceAttachmentIds = referenceAttachmentIds(context);

        log.info("generate_video called for chat {}: {} s, {} attached image(s)", chatId, seconds, referenceAttachmentIds.size());
        log.debug("generate_video prompt for chat {}: {}", chatId, prompt);

        try {
            GeneratedVideoSummary generatedVideoSummary =
                    videoGenerationService.startInChat(prompt, seconds, MediaOrientation.of(orientation), referenceAttachmentIds, userId, chatId);

            if (chatId != null) {
                notificationService.emitGeneratedVideo(chatId, generatedVideoSummary);
            }

            return """
                    Video generation has started: %d seconds, ready in about %d minutes. It will appear in this chat \
                    when it is ready, and the user is notified.
                    Video id: %s

                    You cannot see this video. Do not describe what is in it. Tell the user briefly that it has started \
                    and roughly how long it will take."""
                    .formatted(generatedVideoSummary.seconds(), VideoGenerationService.estimatedMinutes(generatedVideoSummary.seconds()),
                            generatedVideoSummary.videoId());
        } catch (VideoGenerationException videoGenerationException) {
            log.warn("generate_video refused for chat {}: {}", chatId, videoGenerationException.getErrorCode());

            return """
                    The video could not be started: %s
                    Explain this to the user in plain words."""
                    .formatted(videoGenerationException.getMessage());
        } catch (LlmKeyMissingException llmKeyMissingException) {
            return "The video could not be started: the user has no model key set up. Tell them to add one in settings.";
        } catch (RuntimeException runtimeException) {
            log.error("generate_video failed for chat {}: {}", chatId, runtimeException.getClass().getName());
            log.debug("generate_video failure detail", runtimeException);

            return NO_VIDEO;
        }
    }

    private static List<UUID> referenceAttachmentIds(Map<String, Object> context) {
        if (!(context.get(REFERENCE_ATTACHMENT_IDS) instanceof Collection<?> attachmentIds)) {
            return List.of();
        }

        return attachmentIds.stream()
                .filter(UUID.class::isInstance)
                .map(UUID.class::cast)
                .toList();
    }
}
