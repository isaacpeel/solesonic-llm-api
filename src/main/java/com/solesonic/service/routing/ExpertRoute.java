package com.solesonic.service.routing;

import java.util.List;
import java.util.Map;

/**
 * Everything the chat knows of one expert agent it sends messages to: which messages, and what the agent is told with them.
 * Adding an expert is adding a component that implements this; {@link TurnRouter} finds it.
 */
public interface ExpertRoute {

    /**
     * The registered name of the agent.
     */
    String agentName();

    /**
     * The questions that decide whether a message is for this expert; empty when it can't be.
     */
    List<Intent> intents(RoutingTurn turn);

    /**
     * Whether the message is this expert's when nothing else matches it, without asking the decision model.
     */
    default boolean claims(RoutingTurn turn) {
        return false;
    }

    /**
     * What the agent is told of the chat, as message metadata.
     */
    default Map<String, Object> context(RoutingTurn turn) {
        return Map.of();
    }

    /**
     * Whether the agent is offered as a slash command too.
     */
    default boolean offeredAsCommand() {
        return true;
    }
}
