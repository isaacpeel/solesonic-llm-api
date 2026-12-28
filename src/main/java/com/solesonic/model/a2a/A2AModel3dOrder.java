package com.solesonic.model.a2a;

import com.solesonic.model.model3d.Model3dKind;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * The design a user approved with the 3D printing expert, for llm-api to have made: one 3D model for each of its pieces.
 *
 * @param pieces       at least one, the main one first
 * @param sizeMm       a sculpt's longest side, or null for the default
 * @param attachmentId the picture it is made from, or null for none
 */
public record A2AModel3dOrder(Model3dKind kind, List<Piece> pieces, @Nullable Integer sizeMm, @Nullable UUID attachmentId) {

    public record Piece(String name, String prompt) {
    }
}
