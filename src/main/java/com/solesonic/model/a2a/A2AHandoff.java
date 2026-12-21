package com.solesonic.model.a2a;

/**
 * A handoff an agent asked for ({@link A2AHandoffExtension}): a transfer names the agent and the message it should
 * be given; a release ends the agent's hold on the chat.
 */
public record A2AHandoff(String action, String agent, String message, String summary) {
    public static final String TRANSFER = "transfer";
    public static final String RELEASE = "release";

    public boolean isTransfer() {
        return TRANSFER.equals(action);
    }

    public boolean isRelease() {
        return RELEASE.equals(action);
    }
}
