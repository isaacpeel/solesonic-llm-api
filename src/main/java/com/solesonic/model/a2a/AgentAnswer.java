package com.solesonic.model.a2a;

/**
 * What one question to an A2A agent came back with, for a caller that uses the answer itself (a tool) rather than
 * streaming it into the chat.
 *
 * @param outcome what happened
 * @param text    the answer; for {@link Outcome#NEEDS_INPUT} the agent's question; for {@link Outcome#FAILED} the
 *                agent's own message, which is safe to show; otherwise empty
 */
public record AgentAnswer(Outcome outcome, String text) {

    public enum Outcome {
        ANSWERED,
        NEEDS_INPUT,
        FAILED,
        TIMED_OUT,
        UNAVAILABLE
    }

    public static AgentAnswer of(Outcome outcome) {
        return new AgentAnswer(outcome, "");
    }
}
