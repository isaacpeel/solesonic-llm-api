package com.solesonic.exception.github;

import org.springframework.http.HttpStatus;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR;
import static org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;
import static org.springframework.http.HttpStatus.TOO_MANY_REQUESTS;

/**
 * A failure of the GitHub connection. The message is for the log; a client gets the {@link Failure}'s own.
 */
public class GithubException extends RuntimeException {

    public enum Failure {
        /** The grant is gone or was never given, or the consent can't be accepted. The user must connect again. */
        RECONNECT_REQUIRED(BAD_REQUEST, "GitHub access is no longer valid. Reconnect your GitHub account."),
        RATE_LIMITED(TOO_MANY_REQUESTS, "GitHub is limiting requests. Please try again later."),
        UPSTREAM_UNAVAILABLE(SERVICE_UNAVAILABLE, "GitHub is temporarily unavailable. Please try again."),
        INTERNAL(INTERNAL_SERVER_ERROR, "Internal service error. Please contact Isaac.");

        private final HttpStatus status;
        private final String userMessage;

        Failure(HttpStatus status, String userMessage) {
            this.status = status;
            this.userMessage = userMessage;
        }

        public HttpStatus status() {
            return status;
        }

        public String userMessage() {
            return userMessage;
        }
    }

    private final Failure failure;

    public GithubException(Failure failure, String message) {
        super(message);
        this.failure = failure;
    }

    public Failure failure() {
        return failure;
    }
}
