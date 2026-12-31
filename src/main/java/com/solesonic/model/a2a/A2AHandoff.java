package com.solesonic.model.a2a;

import org.jspecify.annotations.Nullable;

/**
 * What an agent asked for as it ended its turn ({@link A2AHandoffExtension}): a release hands the message back, and a 3D model
 * order has the model made.
 */
public record A2AHandoff(String action, @Nullable String summary, @Nullable A2AModel3dOrder model3dOrder) {
    public static final String RELEASE = "release";
    public static final String GENERATE_3D_MODEL = "generate_3d_model";

    public static A2AHandoff release(@Nullable String summary) {
        return new A2AHandoff(RELEASE, summary, null);
    }

    public static A2AHandoff order(A2AModel3dOrder model3dOrder) {
        return new A2AHandoff(GENERATE_3D_MODEL, null, model3dOrder);
    }

    public boolean isRelease() {
        return RELEASE.equals(action);
    }
}
