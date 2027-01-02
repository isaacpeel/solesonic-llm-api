package com.solesonic.model.agentupdate;

import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.UUID;

/**
 * What an agent sends to {@code POST /agent-updates}. Every field but {@code groupName} and
 * {@code pinAgent} is required; {@code groupName} defaults to the agent's group (e.g. "Jobs").
 *
 * @param pinAgent note the agent as the one that spoke last in the new chat, so the user's reply about it reaches it
 * @param card     optional, as an agent sends one over A2A: shown in place of {@code markdown}, which stays required for when it can't be
 */
public record AgentUpdateRequest(UUID userId,
                                 String agent,
                                 String title,
                                 String markdown,
                                 String idempotencyKey,
                                 String groupName,
                                 Boolean pinAgent,
                                 @Nullable Card card) {

    public record Card(@Nullable String activityType, @Nullable Map<String, Object> content) {
    }
}
