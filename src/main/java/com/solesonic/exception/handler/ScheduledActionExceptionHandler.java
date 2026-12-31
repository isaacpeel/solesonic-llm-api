package com.solesonic.exception.handler;

import com.solesonic.exception.scheduled.ScheduledActionException;
import com.solesonic.model.scheduled.ScheduledActionErrorResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;

@Order(Ordered.HIGHEST_PRECEDENCE)
@ControllerAdvice
public class ScheduledActionExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ScheduledActionExceptionHandler.class);

    @ExceptionHandler(ScheduledActionException.class)
    public ResponseEntity<ScheduledActionErrorResponse> handle(ScheduledActionException exception) {
        HttpStatus status = switch (exception.getErrorCode()) {
            case ACTION_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case INVALID_ACTION -> HttpStatus.BAD_REQUEST;
            case ACTION_LIMIT_REACHED -> HttpStatus.CONFLICT;
        };

        log.info("Responding {} to a scheduled action request: {}", status.value(), exception.getErrorCode());

        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ScheduledActionErrorResponse(exception.getErrorCode(), exception.getMessage()));
    }
}
