package com.solesonic.model.model3d;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Locale;

/**
 * Where a 3D model is, as the 3D service reports it. Sent lower case.
 */
public enum Model3dStatus {
    QUEUED, IN_PROGRESS, COMPLETED, FAILED;

    @JsonValue
    public String value() {
        return name().toLowerCase(Locale.ROOT);
    }

    public boolean isPending() {
        return this == QUEUED || this == IN_PROGRESS;
    }

    /**
     * @return the status the service reported; anything it does not know is treated as still being made
     */
    public static Model3dStatus of(String value) {
        return switch (value == null ? "" : value.toLowerCase(Locale.ROOT)) {
            case "queued" -> QUEUED;
            case "completed" -> COMPLETED;
            case "failed" -> FAILED;
            default -> IN_PROGRESS;
        };
    }
}
