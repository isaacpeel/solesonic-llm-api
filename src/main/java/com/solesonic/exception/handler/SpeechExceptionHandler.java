package com.solesonic.exception.handler;

import com.solesonic.exception.speech.SpeechException;
import com.solesonic.model.speech.SpeechFailure;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;

/**
 * Real status codes for failed speech. Highest precedence, or {@link GeneralExceptionHandler} would
 * answer with a chat-shaped {@code 200}.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@ControllerAdvice
public class SpeechExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(SpeechExceptionHandler.class);

    @ExceptionHandler(SpeechException.class)
    public ResponseEntity<SpeechFailure> handleSpeech(SpeechException speechException) {
        HttpStatus status = switch (speechException.getErrorCode()) {
            case INVALID_TEXT -> HttpStatus.BAD_REQUEST;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case RATE_LIMITED -> HttpStatus.TOO_MANY_REQUESTS;
            case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            case TIMEOUT -> HttpStatus.GATEWAY_TIMEOUT;
        };

        log.info("Responding {} to speech: {}", status, speechException.getErrorCode());

        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new SpeechFailure(speechException.getErrorCode(), speechException.getMessage()));
    }
}
