package com.solesonic.model.identity;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

import java.time.ZonedDateTime;
import java.util.UUID;

/**
 * A user's consent for an agent to act for them while they are not signed in (agentic identity, Phase 5).
 * Active while {@code revoked} is null; at most one active row per (user, agent).
 */
@Entity
public class AgentDelegation {
    @Id
    private UUID id;

    private UUID userId;

    private String agent;

    private ZonedDateTime created;

    private ZonedDateTime lastUsed;

    private ZonedDateTime revoked;

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public UUID getUserId() {
        return userId;
    }

    public void setUserId(UUID userId) {
        this.userId = userId;
    }

    public String getAgent() {
        return agent;
    }

    public void setAgent(String agent) {
        this.agent = agent;
    }

    public ZonedDateTime getCreated() {
        return created;
    }

    public void setCreated(ZonedDateTime created) {
        this.created = created;
    }

    public ZonedDateTime getLastUsed() {
        return lastUsed;
    }

    public void setLastUsed(ZonedDateTime lastUsed) {
        this.lastUsed = lastUsed;
    }

    public ZonedDateTime getRevoked() {
        return revoked;
    }

    public void setRevoked(ZonedDateTime revoked) {
        this.revoked = revoked;
    }
}
