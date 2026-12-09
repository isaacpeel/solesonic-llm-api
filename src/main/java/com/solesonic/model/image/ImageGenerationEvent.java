package com.solesonic.model.image;

/**
 * A frame of an image generation, as it reaches the client over SSE: any number of {@code progress}
 * frames, then one terminal frame, {@code complete} with the image or {@code error}.
 */
public sealed interface ImageGenerationEvent permits GeneratedImageSummary, ImageGenerationFailure, ImageGenerationProgress {

    String PROGRESS = "progress";
    String COMPLETE = "complete";
    String ERROR = "error";

    /**
     * The SSE event name this frame is published under. The frontend routes on it, so the values are
     * part of the API contract.
     */
    String eventName();
}
