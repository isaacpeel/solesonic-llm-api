package com.solesonic.model.a2a;

/**
 * A handoff an agent asked for ({@link A2AHandoffExtension}): a transfer names the agent and the message it should
 * be given; a release ends the agent's hold on the chat; a 3D model order ends it by having the model made.
 */
public record A2AHandoff(String action, String agent, String message, String summary, A2AModel3dOrder model3dOrder) {
    public static final String TRANSFER = "transfer";
    public static final String RELEASE = "release";
    public static final String GENERATE_3D_MODEL = "generate_3d_model";

    public A2AHandoff(String action, String agent, String message, String summary) {
        this(action, agent, message, summary, null);
    }

    public boolean isTransfer() {
        return TRANSFER.equals(action);
    }

    public boolean isRelease() {
        return RELEASE.equals(action);
    }

    public boolean isModel3dOrder() {
        return GENERATE_3D_MODEL.equals(action);
    }
}
