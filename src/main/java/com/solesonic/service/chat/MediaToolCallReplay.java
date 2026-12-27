package com.solesonic.service.chat;

import com.solesonic.model.image.GeneratedImageSummary;
import com.solesonic.model.model3d.Generated3dModelSummary;
import com.solesonic.model.model3d.Model3dKind;
import com.solesonic.model.model3d.Model3dStatus;
import com.solesonic.model.video.GeneratedVideoSummary;
import com.solesonic.model.video.VideoStatus;
import com.solesonic.service.image.GeneratedImageService;
import com.solesonic.service.model3d.Generated3dModelService;
import com.solesonic.service.video.GeneratedVideoService;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.solesonic.tools.ImageGenerationTool.GENERATE_IMAGE;
import static com.solesonic.tools.Model3dGenerationTool.GENERATE_3D_MODEL;
import static com.solesonic.tools.VideoGenerationTool.GENERATE_VIDEO;

/**
 * The image, video and 3D model tool calls of a chat's earlier turns, as the messages the model saw when it made them.
 * <p>
 * Rebuilt from the stored images, videos and models, not from the message's tool log: the log's arguments are cut short for
 * display, so they are not always valid JSON, and a stored image is proof that the call worked. A call that produced
 * nothing is not replayed; the reply that followed it says so.
 */
@Component
public class MediaToolCallReplay {
    private static final String IMAGE_RESULT = "The image was generated successfully and is already displayed to the user. "
            + "You cannot see it.";
    private static final String VIDEO_RESULT = "Video generation was started and the video is displayed to the user when "
            + "it is ready. You cannot see it.";
    private static final String VIDEO_FAILED = "The video could not be generated.";
    private static final String MODEL_3D_RESULT = "The 3D model was started and is displayed to the user with its files when it is "
            + "ready. You cannot see it.";
    private static final String MODEL_3D_FAILED = "The 3D model could not be generated.";

    private final GeneratedImageService generatedImageService;
    private final GeneratedVideoService generatedVideoService;
    private final Generated3dModelService generated3dModelService;
    private final JsonMapper jsonMapper;

    public MediaToolCallReplay(GeneratedImageService generatedImageService,
                               GeneratedVideoService generatedVideoService,
                               Generated3dModelService generated3dModelService,
                               JsonMapper jsonMapper) {
        this.generatedImageService = generatedImageService;
        this.generatedVideoService = generatedVideoService;
        this.generated3dModelService = generated3dModelService;
        this.jsonMapper = jsonMapper;
    }

    /**
     * By assistant message: one message that makes the turn's calls, then one with their results.
     */
    Map<UUID, List<Message>> byMessageId(UUID chatId) {
        Map<UUID, List<Call>> callsByMessageId = new LinkedHashMap<>();
        List<GeneratedImageSummary> images = generatedImageService.forChat(chatId);

        if (!images.isEmpty()) {
            Set<UUID> changedImageIds = generatedImageService.changedImageIds(chatId);

            for (GeneratedImageSummary image : images) {
                String arguments = jsonMapper.writeValueAsString(
                        new ImageArguments(image.prompt(), changedImageIds.contains(image.imageId())));

                callsByMessageId.computeIfAbsent(image.chatMessageId(), _ -> new ArrayList<>())
                        .add(new Call(image.imageId(), GENERATE_IMAGE, arguments, IMAGE_RESULT));
            }
        }

        for (GeneratedVideoSummary video : generatedVideoService.forChat(chatId)) {
            String arguments = jsonMapper.writeValueAsString(new VideoArguments(video.prompt(), video.seconds()));

            callsByMessageId.computeIfAbsent(video.chatMessageId(), _ -> new ArrayList<>())
                    .add(new Call(video.videoId(), GENERATE_VIDEO, arguments,
                            video.status() == VideoStatus.FAILED ? VIDEO_FAILED : VIDEO_RESULT));
        }

        for (Generated3dModelSummary model : generated3dModelService.forChat(chatId)) {
            String arguments = jsonMapper.writeValueAsString(new Model3dArguments(model.kind(), model.prompt()));

            callsByMessageId.computeIfAbsent(model.chatMessageId(), _ -> new ArrayList<>())
                    .add(new Call(model.modelId(), GENERATE_3D_MODEL, arguments,
                            model.status() == Model3dStatus.FAILED ? MODEL_3D_FAILED : MODEL_3D_RESULT));
        }

        Map<UUID, List<Message>> messagesByMessageId = new HashMap<>();
        callsByMessageId.forEach((messageId, calls) -> messagesByMessageId.put(messageId, messages(calls)));

        return messagesByMessageId;
    }

    private static List<Message> messages(List<Call> calls) {
        AssistantMessage request = AssistantMessage.builder()
                .content("")
                .toolCalls(calls.stream()
                        .map(call -> new AssistantMessage.ToolCall(call.id().toString(), "function", call.name(), call.arguments()))
                        .toList())
                .build();

        ToolResponseMessage results = ToolResponseMessage.builder()
                .responses(calls.stream()
                        .map(call -> new ToolResponseMessage.ToolResponse(call.id().toString(), call.name(), call.result()))
                        .toList())
                .build();

        return List.of(request, results);
    }

    private record Call(UUID id, String name, String arguments, String result) {
    }

    /** The parameters of {@code ImageGenerationTool.generateImage}. */
    private record ImageArguments(String prompt, boolean changePreviousImage) {
    }

    /** The parameters of {@code VideoGenerationTool.generateVideo}. */
    private record VideoArguments(String prompt, int seconds) {
    }

    /** The parameters of {@code Model3dGenerationTool.generate3dModel}. */
    private record Model3dArguments(Model3dKind kind, String prompt) {
    }
}
