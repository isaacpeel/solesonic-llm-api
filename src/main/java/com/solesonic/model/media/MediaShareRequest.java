package com.solesonic.model.media;

import java.util.UUID;

/**
 * Shares the caller's own image or video with the user who has {@code username}.
 */
public record MediaShareRequest(MediaKind kind, UUID mediaId, String username) {
}
