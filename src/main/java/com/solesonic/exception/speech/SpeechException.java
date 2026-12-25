package com.solesonic.exception.speech;

import com.solesonic.model.speech.SpeechErrorCode;

/**
 * Speech that could not be made. It carries no cause: an upstream error can repeat the text, which
 * must not reach a log.
 */
public class SpeechException extends RuntimeException {
    private final SpeechErrorCode errorCode;

    public SpeechException(SpeechErrorCode errorCode) {
        super(errorCode.userMessage());
        this.errorCode = errorCode;
    }

    public SpeechErrorCode getErrorCode() {
        return errorCode;
    }
}
