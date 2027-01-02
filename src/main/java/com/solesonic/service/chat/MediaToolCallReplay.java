package com.solesonic.service.chat;

import com.solesonic.model.a2a.A2AActivityExtension;
import com.solesonic.model.image.GeneratedImageSummary;
import com.solesonic.model.pipeline.PipelineAgentState;
import com.solesonic.model.pipeline.PipelineRunSummary;
import com.solesonic.model.video.GeneratedVideoSummary;
import com.solesonic.model.video.VideoStatus;
import com.solesonic.service.image.GeneratedImageService;
import com.solesonic.model.chat.ActivitySnapshot;
import com.solesonic.service.google.GoogleCalendarService;
import com.solesonic.service.pipeline.PipelineRunService;
import com.solesonic.service.video.GeneratedVideoService;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.solesonic.tools.AskUserTool.ASK_USER;
import static com.solesonic.tools.ExpertsTool.ASK_EXPERTS;
import static com.solesonic.tools.ImageGenerationTool.GENERATE_IMAGE;
import static com.solesonic.tools.VideoGenerationTool.GENERATE_VIDEO;

/**
 * The image and video tool calls of a chat's earlier turns, as the messages the model saw when it made them.
 * <p>
 * Rebuilt from the stored images and videos, not from the message's tool log: the log's arguments are cut short for
 * display, so they are not always valid JSON, and a stored image is proof that the call worked. A call that produced
 * nothing is not replayed; the reply that followed it says so.
 */
@Component
public class MediaToolCallReplay {
    private static final String IMAGE_RESULT = "The image was generated successfully and is already displayed to the user. "
            + "You cannot see it.";
    private static final String VIDEO_RESULT = "Video generation was started and the video is displayed to the user when "
            + "it is ready. You cannot see it.";
    //A status call, not a start: the history must not read as a pattern of starting deploys.
    private static final String GET_PIPELINE_STATUS = "woodpecker_get_pipeline_status";
    private static final String PIPELINE_RESULT = "Run %d of the deploy pipeline %s is shown to the user as a card that stays up to "
            + "date. Its state when last read: %s.";
    private static final String LIST_CALENDAR_EVENTS = "list_calendar_events";
    private static final String VIDEO_FAILED = "The video could not be generated.";

    /** Of a card in the history: a long list would fill the model's context on every later turn. */
    private static final int MAX_CARD_CHARACTERS = 12_000;

    private final GeneratedImageService generatedImageService;
    private final GeneratedVideoService generatedVideoService;
    private final PipelineRunService pipelineRunService;
    private final JsonMapper jsonMapper;

    public MediaToolCallReplay(GeneratedImageService generatedImageService,
                               GeneratedVideoService generatedVideoService,
                               PipelineRunService pipelineRunService,
                               JsonMapper jsonMapper) {
        this.generatedImageService = generatedImageService;
        this.generatedVideoService = generatedVideoService;
        this.pipelineRunService = pipelineRunService;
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

        for (PipelineRunSummary run : pipelineRunService.forChat(chatId)) {
            List<String> agents = run.agents() == null ? null : run.agents().stream().map(PipelineAgentState::name).toList();

            callsByMessageId.computeIfAbsent(run.chatMessageId(), _ -> new ArrayList<>())
                    .add(new Call(run.pipelineRunId(), GET_PIPELINE_STATUS,
                            jsonMapper.writeValueAsString(new PipelineArguments(run.name(), agents)),
                            PIPELINE_RESULT.formatted(run.run(), run.name(), run.state())));
        }

        Map<UUID, List<Message>> messagesByMessageId = new HashMap<>();
        callsByMessageId.forEach((messageId, calls) -> messagesByMessageId.put(messageId, messages(calls)));

        return messagesByMessageId;
    }

    /**
     * The calls behind the cards a message showed, with what they showed: a reply can be a card and no words, and the next message may be
     * about it. Empty for none.
     */
    List<Message> activities(@Nullable List<ActivitySnapshot> activities) {
        if (activities == null) {
            return List.of();
        }

        List<Call> calls = activities.stream()
                .map(this::activityCall)
                .filter(Objects::nonNull)
                .toList();

        return calls.isEmpty() ? List.of() : messages(calls);
    }

    /** What a message's cards showed, as text for an agent: a reply can be a card and no words, and "the first one" is then on it. */
    String said(@Nullable List<ActivitySnapshot> activities) {
        return activities == null ? "" : activities.stream()
                .map(activity -> "(Shown as a card: " + activity.activityType() + ") "
                        + StringUtils.abbreviate(jsonMapper.writeValueAsString(activity.content()), MAX_CARD_CHARACTERS) + "\n")
                .collect(Collectors.joining());
    }

    private @Nullable Call activityCall(ActivitySnapshot activity) {
        UUID id = UUID.fromString(activity.messageId());
        Map<String, Object> content = activity.content();

        return switch (activity.activityType()) {
            case GoogleCalendarService.CalendarCard.TYPE -> new Call(id, LIST_CALENDAR_EVENTS,
                    jsonMapper.writeValueAsString(new CalendarArguments(content.get("from"), content.get("to"))),
                    "The user was shown these events as a card: " + jsonMapper.writeValueAsString(content.get("events")));
            //An expert's card, whose reply names few of the games: "add the Spurs game to my calendar" needs its time.
            case A2AActivityExtension.SCHEDULE -> new Call(id, ASK_EXPERTS,
                    jsonMapper.writeValueAsString(new ExpertArguments(Objects.toString(content.get("title"), A2AActivityExtension.SCHEDULE))),
                    "The user was shown these games as a card, with the times in " + content.get("timeZone") + " (start is in UTC here): "
                            + jsonMapper.writeValueAsString(content.get("games")));
            case A2AActivityExtension.QUESTION -> new Call(id, ASK_USER,
                    jsonMapper.writeValueAsString(new QuestionArguments(content.get("question"), content.get("options"))),
                    "The user was asked this, and could click an answer or type their own.");
            case String type when A2AActivityExtension.isAgentType(type) -> new Call(id, ASK_EXPERTS,
                    jsonMapper.writeValueAsString(new ExpertArguments(Objects.toString(content.get("title"), type))),
                    "The user was shown this as a card: "
                            + StringUtils.abbreviate(jsonMapper.writeValueAsString(content), MAX_CARD_CHARACTERS));
            default -> null;
        };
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

    /** The parameters of {@code GoogleCalendarTools.list}. */
    private record CalendarArguments(Object from, Object to) {
    }

    /** The parameters of {@code ExpertsTool.askExperts}. */
    private record ExpertArguments(String question) {
    }

    /** The parameters of {@code AskUserTool.askUser}. */
    private record QuestionArguments(Object question, Object options) {
    }

    private record Call(UUID id, String name, String arguments, String result) {
    }

    /** The parameters of the MCP server's {@code woodpecker_get_pipeline_status}. */
    private record PipelineArguments(String pipeline, List<String> agents) {
    }

    /** The parameters of {@code ImageGenerationTool.generateImage}. */
    private record ImageArguments(String prompt, boolean changePreviousImage) {
    }

    /** The parameters of {@code VideoGenerationTool.generateVideo}. */
    private record VideoArguments(String prompt, int seconds) {
    }
}
