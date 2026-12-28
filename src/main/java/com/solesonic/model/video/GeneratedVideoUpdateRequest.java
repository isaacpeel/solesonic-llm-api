package com.solesonic.model.video;

/**
 * The whole of what an update may write: the display name. The clip and its provenance never change.
 */
public record GeneratedVideoUpdateRequest(String name) {
}
