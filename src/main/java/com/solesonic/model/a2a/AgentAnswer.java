package com.solesonic.model.a2a;

import com.solesonic.model.chat.ModelCallMetadata;

import java.util.List;

/**
 * What one question to an A2A agent came back with, for a caller that uses the answer itself (a tool) rather than
 * streaming it into the chat.
 *
 * @param outcome what happened
 * @param text    the answer; for {@link Outcome#NEEDS_INPUT} the agent's question; for {@link Outcome#FAILED} the
 *                agent's own message, which is safe to show; otherwise empty
 * @param modelCalls the model calls the agent reported with a finished answer ({@link A2AResponseMetadataExtension});
 *                   only a call that wrote text of the answer carries a speed
 */
public record AgentAnswer(Outcome outcome, String text, List<ModelCallMetadata> modelCalls) {

    public AgentAnswer(Outcome outcome, String text) {
        this(outcome, text, List.of());
    }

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
