package com.solesonic.model.video;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Locale;

/**
 * Where a video is, as the video service reports it. Stored and sent lower case, as OpenAI spells it.
 */
public enum VideoStatus {
    QUEUED, IN_PROGRESS, COMPLETED, FAILED;

    @JsonValue
    public String value() {
        return name().toLowerCase(Locale.ROOT);
    }

    public boolean isTerminal() {
        return this == COMPLETED || this == FAILED;
    }

    /**
     * @return the status the video service reported; anything it does not know is treated as still rendering
     */
    public static VideoStatus of(String value) {
        if (value == null) {
            return IN_PROGRESS;
        }

        return switch (value.toLowerCase(Locale.ROOT)) {
            case "queued" -> QUEUED;
            case "completed" -> COMPLETED;
            case "failed" -> FAILED;
            default -> IN_PROGRESS;
        };
    }
}
