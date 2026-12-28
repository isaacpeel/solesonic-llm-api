package com.solesonic.model.session;

import java.util.UUID;

/**
 * {@code name} is the name the agent knows the participant by. {@code avatar} is the participant's
 * Keycloak {@code picture} attribute — a base64 data URI, or null when they have none (or Keycloak
 * could not be reached); it rides the session payload so the shared-session header can show real
 * images without fetching anything itself.
 */
public record SessionParticipantSummary(UUID userId, int seat, String name, String username, boolean left, String avatar) {

    public SessionParticipantSummary(UUID userId, int seat, String name, String username, boolean left) {
        this(userId, seat, name, username, left, null);
    }
}
