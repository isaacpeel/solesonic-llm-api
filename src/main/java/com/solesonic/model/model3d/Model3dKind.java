package com.solesonic.model.model3d;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.List;
import java.util.Locale;

/**
 * How a printable 3D model is made. A sculpt is shaped from a picture, so its looks matter; a part is designed as CAD, so
 * its dimensions do, and it also comes as STEP, which CAD programs can edit.
 */
public enum Model3dKind {
    SCULPT(List.of(Model3dFormat.STL, Model3dFormat.THREE_MF)),
    PART(List.of(Model3dFormat.STL, Model3dFormat.THREE_MF, Model3dFormat.STEP));

    private final List<Model3dFormat> formats;

    Model3dKind(List<Model3dFormat> formats) {
        this.formats = formats;
    }

    @JsonValue
    public String value() {
        return name().toLowerCase(Locale.ROOT);
    }

    public List<Model3dFormat> formats() {
        return formats;
    }
}
