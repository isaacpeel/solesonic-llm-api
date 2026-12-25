package com.solesonic.model.speech;

/**
 * The closed set of speech failures. The message is safe to show the user; the upstream detail never
 * leaves the API.
 */
public enum SpeechErrorCode {
    INVALID_TEXT("There is nothing to read aloud, or it is too long."),
    FORBIDDEN("You do not have access to speech."),
    RATE_LIMITED("Too much speech is being made right now. Please try again in a moment."),
    UNAVAILABLE("Speech is unavailable right now. Please try again shortly."),
    TIMEOUT("Speech is taking longer than expected. Please try again.");

    private final String userMessage;

    SpeechErrorCode(String userMessage) {
        this.userMessage = userMessage;
    }

    public String userMessage() {
        return userMessage;
    }
}
