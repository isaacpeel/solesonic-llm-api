package com.solesonic.exception.handler;

import com.solesonic.exception.video.VideoGenerationException;
import com.solesonic.model.video.VideoGenerationFailure;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;

/**
 * Maps a refused video request onto a status code and a {@link VideoGenerationFailure} body.
 * {@link Ordered#HIGHEST_PRECEDENCE} so {@link GeneralExceptionHandler}'s catch-all does not turn it
 * into a chat-shaped {@code 200}.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@ControllerAdvice
public class VideoGenerationExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(VideoGenerationExceptionHandler.class);

    @ExceptionHandler(VideoGenerationException.class)
    public ResponseEntity<VideoGenerationFailure> handleVideoGeneration(VideoGenerationException videoGenerationException) {
        HttpStatus status = status(videoGenerationException);

        log.info("Responding {} to video generation: {}", status, videoGenerationException.getErrorCode());

        return ResponseEntity.status(status)
                .body(new VideoGenerationFailure(videoGenerationException.getErrorCode(), videoGenerationException.getMessage()));
    }

    private static HttpStatus status(VideoGenerationException videoGenerationException) {
        return switch (videoGenerationException.getErrorCode()) {
            case INVALID_PROMPT, INVALID_DURATION, INVALID_REFERENCE_IMAGE -> HttpStatus.BAD_REQUEST;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case RATE_LIMITED -> HttpStatus.TOO_MANY_REQUESTS;
            case GENERATION_TIMEOUT -> HttpStatus.GATEWAY_TIMEOUT;
            case BACKEND_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            case GENERATION_FAILED, INTERNAL -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
    }
}
