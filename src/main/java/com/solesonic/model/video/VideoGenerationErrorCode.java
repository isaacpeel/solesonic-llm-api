package com.solesonic.model.video;

/**
 * The closed set of video generation failures the client renders copy for. Every failure collapses
 * onto one of these before it leaves the API; the raw detail is logged server-side only.
 */
public enum VideoGenerationErrorCode {

    INVALID_PROMPT("Describe the video you want before generating one."),

    INVALID_DURATION("That length is not available. Ask for a video between 1 and 120 seconds."),

    INVALID_REFERENCE_IMAGE("That image could not be animated. Use one of your own PNG, JPEG or WebP images."),

    FORBIDDEN("You do not have access to video generation."),

    /**
     * You already have a video rendering, too many are rendering, or the key is over its limit.
     */
    RATE_LIMITED("A video is already being made. Wait for it to finish, then try again."),

    BACKEND_UNAVAILABLE("Video generation is unavailable right now. Please try again shortly."),

    GENERATION_FAILED("The video could not be generated. Please try again."),

    GENERATION_TIMEOUT("The video took too long to generate. Please try again."),

    INTERNAL("Video generation failed unexpectedly. Please try again.");

    private final String userMessage;

    VideoGenerationErrorCode(String userMessage) {
        this.userMessage = userMessage;
    }

    public String userMessage() {
        return userMessage;
    }
}
