package com.solesonic.exception.model3d;

import org.jspecify.annotations.Nullable;

/**
 * solesonic-3d-generation refused a request or could not be reached.
 */
public class Model3dServiceException extends RuntimeException {
    private final @Nullable String userMessage;

    public Model3dServiceException(String message, @Nullable String userMessage, @Nullable Throwable cause) {
        super(message, cause);
        this.userMessage = userMessage;
    }

    /**
     * Why, in the service's own words for the user; null when it gave none.
     */
    public @Nullable String getUserMessage() {
        return userMessage;
    }
}
