package com.solesonic.model.agentupdate;

import java.util.UUID;

/**
 * What an agent sends to {@code POST /agent-updates}. Every field but {@code groupName} and
 * {@code pinAgent} is required; {@code groupName} defaults to the agent's group (e.g. "Jobs").
 *
 * @param pinAgent note the agent as the one that spoke last in the new chat, so the user's reply about it reaches it
 */
public record AgentUpdateRequest(UUID userId,
                                 String agent,
                                 String title,
                                 String markdown,
                                 String idempotencyKey,
                                 String groupName,
                                 Boolean pinAgent) {
}
