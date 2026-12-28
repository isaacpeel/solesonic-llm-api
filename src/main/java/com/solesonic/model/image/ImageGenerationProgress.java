package com.solesonic.model.image;

/**
 * A progress frame of an image generation in flight. Any number precede the terminal frame.
 *
 * @param stage   PREPARING, WAITING, UPLOADING, QUEUED, GENERATING, FINISHING or SAVING
 * @param percent 0 to 99; the terminal frame is the end
 * @param message a short user-safe label, e.g. "Generating, step 12 of 20"
 */
public record ImageGenerationProgress(String stage, int percent, String message) implements ImageGenerationEvent {

    public static final String WAITING = "WAITING";
    public static final String SAVING = "SAVING";

    @Override
    public String eventName() {
        return PROGRESS;
    }
}
