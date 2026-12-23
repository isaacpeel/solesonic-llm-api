package com.solesonic.exception.handler;

import com.solesonic.api.chat.BrokerAttachmentController;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * Answers an unexpected failure of {@link BrokerAttachmentController} with a bare {@code 500}.
 * <p>
 * {@link GeneralExceptionHandler} would answer it with a chat-shaped {@code 200}, which the MCP server would take for
 * the file and put on the Jira issue. The order places this before that handler, and after the highest-precedence
 * ones that give refusals their status.
 */
@Order(0)
@ControllerAdvice(assignableTypes = BrokerAttachmentController.class)
public class BrokerAttachmentExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(BrokerAttachmentExceptionHandler.class);

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Void> handleMalformedId(MethodArgumentTypeMismatchException malformedId) {
        log.debug("Rejected argument {}", malformedId.getName());

        return ResponseEntity.badRequest().build();
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Void> handleException(Exception exception) {
        log.error("Could not serve a chat attachment to the broker", exception);

        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
    }
}
