package com.solesonic.model.a2a;

import org.a2aproject.sdk.spec.Artifact;
import org.a2aproject.sdk.spec.DataPart;
import org.a2aproject.sdk.spec.Part;
import org.jspecify.annotations.Nullable;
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
    public static final String INJURIES = "injuries";
    public static final String BOX_SCORE = "box-score";
    public static final String WATCH = "watch";
    public static final String PRODUCTS = "products";
    public static final String RECIPE = "recipe";
    public static final String PLACES = "places";
    public static final String TOUR_DATES = "tour-dates";
    public static final String ITINERARY = "itinerary";
    public static final String LOG_ERRORS = "log-errors";
    public static final String LOG_HEALTH = "log-health";
    public static final String LOG_TIMELINE = "log-timeline";
    public static final String NETWORK_USAGE = "network-usage";
    public static final String ISSUES = "issues";
    public static final String PULL_REQUESTS = "pull-requests";
    public static final String CODE_REVIEW = "code-review";
    public static final String JOBS = "jobs";
    /** Answers to the question the reply asks, one of which the user can send with a click. */
    public static final String QUESTION = "question";

    static final int MAX_CONTENT_CHARACTERS = 64 * 1024;
    private static final String ACTIVITY = "activity";

    /** The cards an agent may send. The others, such as {@code calendar}, are this application's own tools' results. */
    private static final Set<String> AGENT_TYPES = Set.of(SCHEDULE, STANDINGS, PLAYER, TEAM_STATS, LEADERS, INJURIES, BOX_SCORE,
            WATCH, PRODUCTS, RECIPE, PLACES, TOUR_DATES, ITINERARY, LOG_ERRORS, LOG_HEALTH, LOG_TIMELINE, NETWORK_USAGE, ISSUES,
            PULL_REQUESTS, CODE_REVIEW, JOBS, QUESTION);

    private A2AActivityExtension() {
    }

    public static boolean isActivity(Artifact artifact) {
        return data(artifact).isPresent();
    }

    /** Empty, and logged, for a card that an agent may not send or that is too large to keep on a message. */
    public static Optional<A2AActivity> activity(Artifact artifact, JsonMapper jsonMapper) {
        return data(artifact).flatMap(activity -> checked(activity.get("activityType"), activity.get("content"), jsonMapper));
    }

    /** As {@link #activity}, for a card that came another way. */
    public static Optional<A2AActivity> checked(@Nullable Object activityType, @Nullable Object cardContent, JsonMapper jsonMapper) {
        if (!(activityType instanceof String type) || !AGENT_TYPES.contains(type) || !(cardContent instanceof Map<?, ?> content)) {
            log.warn("Ignoring an A2A card of a type that agents don't send");
            return Optional.empty();
        }

        if (jsonMapper.writeValueAsString(content).length() > MAX_CONTENT_CHARACTERS) {
            log.warn("Ignoring an A2A {} card over {} characters", type, MAX_CONTENT_CHARACTERS);
            return Optional.empty();
        }

        return Optional.of(new A2AActivity(type, content));
    }

    public static boolean isAgentType(String activityType) {
        return AGENT_TYPES.contains(activityType);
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
