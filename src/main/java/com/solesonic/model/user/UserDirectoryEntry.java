package com.solesonic.model.user;

import java.util.UUID;

/**
 * A user as the directory shows them to everyone else: never the email. The avatar is their
 * Keycloak {@code picture} attribute — a base64 data URI or null — read live from Keycloak so it
 * never lives in the local {@code user_profile} table.
 */
public record UserDirectoryEntry(UUID userId, String username, String displayName, String avatar) {

    public UserDirectoryEntry(UUID userId, String username, String displayName) {
        this(userId, username, displayName, null);
    }
}
