package com.solesonic.model.identity;

import org.jspecify.annotations.Nullable;

import java.time.ZonedDateTime;

/**
 * One agent the user can let act for them in the background, and whether they have.
 */
public record AgentDelegationResponse(String agent,
                                      boolean granted,
                                      @Nullable ZonedDateTime grantedAt,
                                      @Nullable ZonedDateTime lastUsed) {
}
