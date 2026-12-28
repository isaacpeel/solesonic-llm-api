package com.solesonic.exception.model3d;

import com.solesonic.model.model3d.Model3dErrorCode;

/**
 * A refused or failed 3D model request, as the code and user-safe text the user will see. The real cause is logged where
 * the failure is classified.
 */
public class Model3dGenerationException extends RuntimeException {

    private final Model3dErrorCode errorCode;

    public Model3dGenerationException(Model3dErrorCode errorCode) {
        super(errorCode.userMessage());
        this.errorCode = errorCode;
    }

    public Model3dGenerationException(Model3dErrorCode errorCode, Throwable cause) {
        super(errorCode.userMessage(), cause);
        this.errorCode = errorCode;
    }

    public Model3dErrorCode getErrorCode() {
        return errorCode;
    }
}
