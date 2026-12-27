package com.solesonic.model.a2a;

import com.solesonic.model.model3d.Model3dKind;
import org.jspecify.annotations.Nullable;

import java.util.UUID;

/**
 * The 3D model a user approved with the 3D printing expert, for llm-api to have made.
 *
 * @param sizeMm       a sculpt's longest side, or null for the default
 * @param attachmentId the picture it is made from, or null for none
 */
public record A2AModel3dOrder(Model3dKind kind, String prompt, @Nullable Integer sizeMm, @Nullable UUID attachmentId) {
}
