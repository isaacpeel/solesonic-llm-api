package com.solesonic.model.a2a;

import com.solesonic.model.model3d.Model3dKind;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * The design a user approved with the 3D printing expert, for llm-api to have made: one 3D model for each of its pieces; or a
 * change to one model that exists, which is a single piece whose prompt is the change.
 *
 * @param kind               null for a change
 * @param pieces             at least one, the main one first
 * @param sizeMm             a sculpt's longest side, or null for the default
 * @param attachmentId       the picture it is made from, or null for none
 * @param sourceModelId      the earlier model to change, or null
 * @param sourceAttachmentId the uploaded model file to change, or null
 */
public record A2AModel3dOrder(@Nullable Model3dKind kind, List<Piece> pieces, @Nullable Integer sizeMm, @Nullable UUID attachmentId,
                              @Nullable UUID sourceModelId, @Nullable UUID sourceAttachmentId) {

    public A2AModel3dOrder(Model3dKind kind, List<Piece> pieces, @Nullable Integer sizeMm, @Nullable UUID attachmentId) {
        this(kind, pieces, sizeMm, attachmentId, null, null);
    }

    public boolean isEdit() {
        return sourceModelId != null || sourceAttachmentId != null;
    }

    public record Piece(String name, String prompt) {
    }
}
