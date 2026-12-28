package com.solesonic.identity;

import java.util.Locale;

/**
 * How strictly a hop applies agentic identity (plan: ~/plans/solesonic-llm-api/agentic-identity).
 * <ul>
 *     <li>{@link #OFF}: today's behaviour, nothing is sent or checked.</li>
 *     <li>{@link #OBSERVE}: identity tokens are sent and checks are logged, but nothing is refused.</li>
 *     <li>{@link #ENFORCE}: a missing or failed identity refuses the call.</li>
 * </ul>
 */
public enum IdentityMode {
    OFF,
    OBSERVE,
    ENFORCE;

    public static IdentityMode parse(String value) {
        if (value == null || value.isBlank()) {
            return OFF;
        }

        return valueOf(value.trim().toUpperCase(Locale.ROOT));
    }

    public boolean sends() {
        return this != OFF;
    }

    public boolean enforces() {
        return this == ENFORCE;
    }
}
