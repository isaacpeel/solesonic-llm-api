package com.solesonic.model.a2a;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The design a user approved with the 3D printing expert, for solesonic-3d-generation to make. What it says is between those two:
 * llm-api adds the files of the chat that it names, and passes it on as it is.
 *
 * @param design             as the expert wrote it
 * @param attachmentIds      the pictures it names, empty for none
 * @param sourceAttachmentId the uploaded model file it changes, or null
 */
public record A2AModel3dOrder(Map<String, Object> design, List<UUID> attachmentIds, @Nullable UUID sourceAttachmentId) {
}
