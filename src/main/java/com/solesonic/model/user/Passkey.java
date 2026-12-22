package com.solesonic.model.user;

import java.time.Instant;

/**
 * A passkey as its owner sees it in settings.
 */
public record Passkey(String id, String label, Instant createdAt) {
}
