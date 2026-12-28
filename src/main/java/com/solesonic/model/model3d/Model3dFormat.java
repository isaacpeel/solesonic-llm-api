package com.solesonic.model.model3d;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Arrays;
import java.util.Optional;

/**
 * A file a 3D model comes as. The value is its file extension and what the 3D service calls it.
 */
public enum Model3dFormat {
    STL("stl", "model/stl"),
    THREE_MF("3mf", "model/3mf"),
    STEP("step", "model/step");

    private final String value;
    private final String contentType;

    Model3dFormat(String value, String contentType) {
        this.value = value;
        this.contentType = contentType;
    }

    @JsonValue
    public String value() {
        return value;
    }

    public String contentType() {
        return contentType;
    }

    public static Optional<Model3dFormat> ofContentType(String contentType) {
        return Arrays.stream(values()).filter(format -> format.contentType.equalsIgnoreCase(contentType)).findFirst();
    }

    public static Optional<Model3dFormat> of(String value) {
        return Arrays.stream(values()).filter(format -> format.value.equalsIgnoreCase(value)).findFirst();
    }
}
