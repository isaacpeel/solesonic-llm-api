package com.solesonic.service.user;

import org.springframework.http.HttpStatus;

/**
 * An avatar change that failed: validation (400 malformed, 413 too large, 415 unsupported type) or
 * Keycloak not storing it (502). Carries the status the controller should answer with so the caller learns why without the
 * global exception handlers turning it into a chat-shaped answer.
 */
public class AvatarRejectedException extends RuntimeException {
    private final HttpStatus status;

    public AvatarRejectedException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}