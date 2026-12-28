package com.solesonic.exception.video;

import com.solesonic.model.video.VideoGenerationErrorCode;

/**
 * A refused or failed video request, already mapped onto the code and user-safe text the client will
 * see. The message reaches the browser, so it never carries upstream detail; the real cause travels
 * as the {@code cause} and is logged where the failure is classified.
 */
public class VideoGenerationException extends RuntimeException {

    private final VideoGenerationErrorCode errorCode;

    public VideoGenerationException(VideoGenerationErrorCode errorCode) {
        super(errorCode.userMessage());
        this.errorCode = errorCode;
    }

    public VideoGenerationException(VideoGenerationErrorCode errorCode, Throwable cause) {
        super(errorCode.userMessage(), cause);
        this.errorCode = errorCode;
    }

    public VideoGenerationErrorCode getErrorCode() {
        return errorCode;
    }
}
