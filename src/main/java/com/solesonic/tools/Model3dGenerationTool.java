package com.solesonic.tools;

import com.solesonic.exception.model3d.Model3dGenerationException;
import com.solesonic.model.model3d.Model3dKind;
import com.solesonic.service.chat.events.NotificationService;
import com.solesonic.service.model3d.Model3dGenerationService;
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
 * {@code generate_3d_model}: files for a 3D printer, asked for in chat or with {@code /generate_3d_model}.
 * <p>
 * One tool for both kinds, so the chat model has one place to choose between them. It takes minutes, so this starts the job and
 * returns at once; the chat shows it as pending straight away and with its files when it is ready.
 */
@Component
public class Model3dGenerationTool implements LocalTool {
    private static final Logger log = LoggerFactory.getLogger(Model3dGenerationTool.class);

    public static final String GENERATE_3D_MODEL = "generate_3d_model";

    private static final String NO_MODEL = "The 3D model could not be started. Tell the user it failed and offer to try again.";

    private final Model3dGenerationService model3dGenerationService;
    private final NotificationService notificationService;

    public Model3dGenerationTool(Model3dGenerationService model3dGenerationService, NotificationService notificationService) {
        this.model3dGenerationService = model3dGenerationService;
        this.notificationService = notificationService;
    }

    @Tool(name = GENERATE_3D_MODEL, description = "Makes a 3D model the user can 3D print, and shows it with its STL and 3MF files when it is "
            + "ready (it takes minutes). Use it when the user wants something 3D printed, or asks for an STL, 3MF, STEP or CAD "
            + "file or a 3D model. It always makes a new model; it cannot change an earlier one or a model file the user attached. The 3D printing expert does that: tell the user to ask for the change with /model3d. Images attached to this message are sent along "
            + "automatically; never describe them in the prompt. Several can be used for one model: up to four sides of the same object (front, left, back, right) "
            + "for a sculpt, or any references for a part. "
            + "If the user names no object and attached no image, ask what to make instead of calling this. "
            + "For a part that has to fit something, ask one short question first if a dimension it depends on is missing, such "
            + "as the size of the pipe a clip goes on; choose every other dimension yourself. "
            + "In every other case call it straight away.")
    public String generate3dModel(@ToolParam(description = "sculpt or part. part: a functional object with exact dimensions, "
                                          + "designed as CAD, such as a bracket, box, spacer, adapter, clip, knob or stand; use it whenever the object has to "
                                          + "fit, hold, mount or join something, or the user gives more than one overall size. sculpt: a shape made "
                                          + "from a picture, for its looks, such as a figurine, animal, character, bust, toy or ornament, or an "
                                          + "attached photo turned into 3D. A method the user names always wins: CAD or STEP means part, from a "
                                          + "picture means sculpt. If it must both fit something and look like something, use part and tell the user "
                                          + "the shape will be simple.") Model3dKind kind,
                                  @ToolParam(description = "What to make. For a part: every dimension, hole, count and position the user gave, "
                                          + "with units converted to millimetres, plus the ones you chose. For a sculpt: the single object to show, its pose "
                                          + "and its style, in the user's own words.") String prompt,
                                  @ToolParam(required = false, description = "Only for a sculpt: its longest side in whole millimetres, from 10 to 1000, "
                                          + "when the user gave a size. Leave it out otherwise; the default is 80.") Integer sizeMm,
                                  ToolContext toolContext) {
        Map<String, Object> context = toolContext.getContext();

        if (!(context.get(USER_ID) instanceof UUID userId)) {
            log.error("generate_3d_model was called with no user in the tool context; nothing started");

            return NO_MODEL;
        }

        UUID chatId = context.get(CHAT_ID) instanceof UUID chatIdValue ? chatIdValue : null;

        log.info("generate_3d_model called for chat {}: {}, {} mm", chatId, kind, sizeMm);
        log.debug("generate_3d_model prompt for chat {}: {}", chatId, prompt);

        if (kind == null) {
            return "The 3D model was not started: kind must be sculpt or part. Call the tool again with one of them.";
        }

        try {
            Model3dGenerationService.Started started =
                    model3dGenerationService.start(kind, prompt, sizeMm, referenceAttachmentIds(context), userId, chatId);

            if (chatId != null) {
                notificationService.emitGenerated3dModel(chatId, started.summary());
            }

            String result = started(kind, sizeMm).formatted(started.summary().modelId());

            return started.picturesLeftOut() == null ? result : result + " Also tell them: " + started.picturesLeftOut();
        } catch (Model3dGenerationException model3dGenerationException) {
            log.warn("generate_3d_model refused for chat {}: {}", chatId, model3dGenerationException.getErrorCode());

            return """
                    The 3D model could not be started: %s
                    Explain this to the user in plain words."""
                    .formatted(model3dGenerationException.getMessage());
        } catch (RuntimeException runtimeException) {
            log.error("generate_3d_model failed for chat {}: {}", chatId, runtimeException.getClass().getName());
            log.debug("generate_3d_model failure detail", runtimeException);

            return NO_MODEL;
        }
    }

    private static String started(Model3dKind kind, Integer sizeMm) {
        String tell = kind == Model3dKind.PART
                ? "that it is being designed as CAD from their dimensions, which dimensions you chose yourself, and to check the finished "
                + "measurements before printing."
                : "that it is being sculpted from a picture, %d mm on its longest side, and that sides no picture shows are guessed."
                .formatted(sizeMm == null ? 80 : sizeMm);

        return """
                The 3D model has been started and takes a few minutes. It will appear in this chat with its files when it is \
                ready, and the user is notified.
                3D model id: %s

                You cannot see it. Do not say what it looks like or that it is finished. Tell the user briefly that it has started, """
                + tell;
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
