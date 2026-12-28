package com.solesonic.model.media;

import java.util.UUID;

/**
 * Someone who owns generated images, videos or 3D models, as the admin gallery's user filter lists them.
 *
 * @param username null when no profile has been recorded for the user
 */
public record MediaOwner(UUID userId, String username) {
}
