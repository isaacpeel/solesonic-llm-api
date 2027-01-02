package com.solesonic.model.a2a;

import org.a2aproject.sdk.spec.Artifact;
import org.a2aproject.sdk.spec.DataPart;
import org.a2aproject.sdk.spec.Part;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The A2A extension through which an agent shows its data as a card with its reply: an artifact whose one data part is
 * {@code {"activity": {"activityType": "schedule", "content": {...}}}}. The client names it on every message; the agent sends cards
 * only when it sees it.
 */
public final class A2AActivityExtension {
    private static final Logger log = LoggerFactory.getLogger(A2AActivityExtension.class);

    public static final String URI = "urn:solesonic:a2a:extension:activity:v1";
    public static final String SCHEDULE = "schedule";
    public static final String STANDINGS = "standings";
    public static final String PLAYER = "player";
    public static final String TEAM_STATS = "team-stats";
    public static final String LEADERS = "leaders";
    public static final String BOX_SCORE = "box-score";

    static final int MAX_CONTENT_CHARACTERS = 64 * 1024;
    private static final String ACTIVITY = "activity";

    /** The cards an agent may send. The others, such as {@code calendar}, are this application's own tools' results. */
    private static final Set<String> AGENT_TYPES = Set.of(SCHEDULE, STANDINGS, PLAYER, TEAM_STATS, LEADERS, BOX_SCORE);

    private A2AActivityExtension() {
    }

    public static boolean isActivity(Artifact artifact) {
        return data(artifact).isPresent();
    }

    /** Empty, and logged, for a card that an agent may not send or that is too large to keep on a message. */
    public static Optional<A2AActivity> activity(Artifact artifact, JsonMapper jsonMapper) {
        return data(artifact).flatMap(activity -> {
            if (!(activity.get("activityType") instanceof String type) || !AGENT_TYPES.contains(type)
                    || !(activity.get("content") instanceof Map<?, ?> content)) {
                log.warn("Ignoring an A2A card of a type that agents don't send");
                return Optional.empty();
            }

            if (jsonMapper.writeValueAsString(content).length() > MAX_CONTENT_CHARACTERS) {
                log.warn("Ignoring an A2A {} card over {} characters", type, MAX_CONTENT_CHARACTERS);
                return Optional.empty();
            }

            return Optional.of(new A2AActivity(type, content));
        });
    }

    private static Optional<Map<?, ?>> data(Artifact artifact) {
        if (artifact == null || artifact.parts() == null) {
            return Optional.empty();
        }

        for (Part<?> part : artifact.parts()) {
            if (part instanceof DataPart dataPart
                    && dataPart.data() instanceof Map<?, ?> data
                    && data.get(ACTIVITY) instanceof Map<?, ?> activity) {
                return Optional.of(activity);
            }
        }

        return Optional.empty();
    }

    public record A2AActivity(String activityType, Map<?, ?> content) {
    }
}
