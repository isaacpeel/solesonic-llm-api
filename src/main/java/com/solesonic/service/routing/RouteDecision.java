package com.solesonic.service.routing;

import com.solesonic.model.prompt.SlashCommand;

/**
 * Who answers a message.
 */
public sealed interface RouteDecision {

    /**
     * A tool or prompt command.
     */
    record Command(SlashCommand command) implements RouteDecision {
    }

    /**
     * An expert agent, which acts on the message itself.
     */
    record Expert(String agentName, Reason reason) implements RouteDecision {
    }

    /**
     * The chat model.
     *
     * @param expertsLikely whether the message likely needs {@code ask_experts} ({@link ExpertsHint})
     */
    record ChatModel(boolean expertsLikely) implements RouteDecision {
    }

    enum Reason {
        /** The user named the agent. */
        COMMAND,
        /** The agent's task waits for the user. */
        OPEN_TASK,
        /** The message is one of its intents. */
        INTENT,
        /** The message goes on with what the agent said last. */
        CONTINUING,
        /** The message carries something only it takes. */
        CLAIM
    }
}
