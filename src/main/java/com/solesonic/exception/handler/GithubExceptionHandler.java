package com.solesonic.exception.handler;

import com.solesonic.exception.github.GithubErrorResponse;
import com.solesonic.exception.github.GithubException;
import com.solesonic.exception.github.GithubException.Failure;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;

/**
 * Answers a GitHub failure with a real status code and a stable error code, as {@link GoogleExceptionHandler} does.
 */
@ControllerAdvice
public class GithubExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GithubExceptionHandler.class);

    @ExceptionHandler(GithubException.class)
    public ResponseEntity<GithubErrorResponse> handleGithubException(GithubException githubException) {
        Failure failure = githubException.failure();

        if (failure == Failure.INTERNAL) {
            log.error("GitHub connection failure {} - {}", failure, githubException.getMessage());
        } else {
            log.warn("GitHub connection failure {} - {}", failure, githubException.getMessage());
        }

        return ResponseEntity.status(failure.status())
                .body(new GithubErrorResponse(failure.name(), failure.userMessage()));
    }
}
