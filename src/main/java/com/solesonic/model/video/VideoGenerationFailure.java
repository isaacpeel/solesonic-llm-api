package com.solesonic.model.video;

/**
 * The body of a refused video request: a code the client renders copy for, and user-safe text.
 */
public record VideoGenerationFailure(VideoGenerationErrorCode errorCode, String message) {
}
