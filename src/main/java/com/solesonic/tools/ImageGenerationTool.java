package com.solesonic.tools;

import com.solesonic.model.image.MediaOrientation;
import com.solesonic.exception.image.ImageGenerationException;
import com.solesonic.model.image.GeneratedImageSummary;
import com.solesonic.model.image.ImageGenerationProgress;
import com.solesonic.service.chat.events.NotificationEventMessage;
import com.solesonic.service.chat.events.NotificationService;
import com.solesonic.service.image.ImageGenerationService;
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
import static com.solesonic.service.prompt.PromptService.TYPED_MESSAGE;

/**
 * {@code generate_image}: the chat model deciding to make an image, or the user asking with
 * {@code /generate_image}.
 * <p>
 * The image never passes through the tool result. It is stored and announced on the chat's side
 * channel here, and the model is told only that it exists — and that it cannot see it, because a
 * model told only that an image was generated will describe one anyway. The images the user attached
 * to the message are sent as references from the tool context; the model never handles their bytes.
 */
@Component
public class ImageGenerationTool implements LocalTool {
    private static final Logger log = LoggerFactory.getLogger(ImageGenerationTool.class);

    public static final String GENERATE_IMAGE = "generate_image";

    private static final String PERCENT_TOTAL = "100";

    private static final String NO_IMAGE = "The image could not be generated. Tell the user it failed and offer to try again.";

    private final ImageGenerationService imageGenerationService;
    private final NotificationService notificationService;

    public ImageGenerationTool(ImageGenerationService imageGenerationService, NotificationService notificationService) {
        this.imageGenerationService = imageGenerationService;
        this.notificationService = notificationService;
    }

    @Tool(name = GENERATE_IMAGE, description = "Generates an image from a text prompt and shows it to the user. "
            + "Every new image and every change to an earlier one needs its own call. "
            + "Images the user attached to this message are sent automatically as reference images; never describe "
            + "them in the prompt. "
            + "If the user names no subject and attached no image, such as only 'make a picture' or 'can you make me a picture?', "
            + "do not call this and do not invent a subject: reply with one short question asking what it should show. "
            + "In every other case, including 'surprise me', call it straight away and choose any missing detail yourself. "
            + "Never ask when an image is attached, or about style, shape, mood, setting or colours.")
    public String generateImage(@ToolParam(description = "What the image should show, in the user's own words. When changing "
                                        + "the previous image, only the change, such as 'give the truck tinted windows'.") String prompt,
                                @ToolParam(description = "true when the user wants the last image generated in this chat changed "
                                        + "(a detail, colour, style, pose, background or shape of it): that image is sent along "
                                        + "to be edited. false for a new or different image.") Boolean changePreviousImage,
                                @ToolParam(description = "true when the user's latest message asks for another shape: landscape, portrait, "
                                        + "square, wide, tall, horizontal or vertical. false for every other change, such as a colour, "
                                        + "background, style or added object, and for a new image.") Boolean changeShape,
                                @ToolParam(description = "The shape of the image, always given: landscape (a phone held sideways), portrait (held "
                                        + "upright) or square. Use the shape the user asked for. When they did not say, choose landscape, "
                                        + "unless the subject is clearly taller than wide (one standing person, a tower, a poster, a phone "
                                        + "wallpaper, a story or reel): then portrait. Square only for logos, icons and avatars. Never ask the user "
                                        + "about it.") String orientation,
                                ToolContext toolContext) {
        Map<String, Object> context = toolContext.getContext();

        if (!(context.get(USER_ID) instanceof UUID userId)) {
            log.error("generate_image was called with no user in the tool context; nothing generated");

            return NO_IMAGE;
        }

        UUID chatId = context.get(CHAT_ID) instanceof UUID chatIdValue ? chatIdValue : null;

        List<UUID> referenceAttachmentIds = referenceAttachmentIds(context);

        log.info("generate_image called for chat {} with {} reference image(s)", chatId, referenceAttachmentIds.size());
        log.debug("generate_image prompt for chat {}: {}", chatId, prompt);

        boolean madeFromAnImage = Boolean.TRUE.equals(changePreviousImage) || !referenceAttachmentIds.isEmpty();

        // The model names a shape on every call, so one made from an image keeps that image's shape unless the model
        // also says that the user asked for another.
        MediaOrientation requestedOrientation = madeFromAnImage && !Boolean.TRUE.equals(changeShape)
                ? null
                : MediaOrientation.requested(orientation).orElse(null);

        try {
            String progressToken = "image-generation-" + UUID.randomUUID();

            GeneratedImageSummary generatedImageSummary = imageGenerationService.generateInChat(prompt,
                    referenceAttachmentIds, Boolean.TRUE.equals(changePreviousImage), requestedOrientation,
                    context.get(TYPED_MESSAGE) instanceof String userMessage ? userMessage : null, userId, chatId,
                    chatId == null ? null : imageGenerationProgress -> notificationService.emitProgress(chatId,
                            new NotificationEventMessage(progressToken, chatLabel(imageGenerationProgress),
                                    String.valueOf(imageGenerationProgress.percent()), PERCENT_TOTAL)));

            if (chatId != null) {
                notificationService.emitGeneratedImage(chatId, generatedImageSummary);
            }

            return """
                    The image was generated successfully and is already displayed to the user.
                    Image id: %s

                    You cannot see this image. Do not describe what is in it. Confirm briefly that it is \
                    ready, and offer to generate another if the user wants changes."""
                    .formatted(generatedImageSummary.imageId());
        } catch (ImageGenerationException imageGenerationException) {
            log.warn("generate_image failed for chat {}: {}", chatId, imageGenerationException.getErrorCode());

            return """
                    The image could not be generated: %s
                    Explain this to the user in plain words."""
                    .formatted(imageGenerationException.getMessage());
        } catch (RuntimeException runtimeException) {
            log.error("generate_image failed for chat {}: {}", chatId, runtimeException.getClass().getName());
            log.debug("generate_image failure detail", runtimeException);

            return NO_IMAGE;
        }
    }

    /**
     * One label per stage, not the image service's step-by-step text: chat collapses frames whose
     * label is unchanged into one row that counts up, so a label per step would stack a row per step.
     * The queue label keeps its count of jobs ahead, which changes rarely and is worth seeing.
     */
    static String chatLabel(ImageGenerationProgress imageGenerationProgress) {
        return switch (imageGenerationProgress.stage()) {
            case "WAITING" -> "Waiting for another image to finish";
            case "PREPARING" -> "Preparing the image";
            case "UPLOADING" -> "Uploading the reference image";
            case "QUEUED" -> imageGenerationProgress.message() == null ? "Waiting for the GPU" : imageGenerationProgress.message();
            case "FINISHING", "SAVING" -> "Finishing the image";
            default -> "Generating the image";
        };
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
