package com.solesonic.model.speech;

/** Body of a failed {@code POST /speech}. */
public record SpeechFailure(SpeechErrorCode code, String message) {
}
