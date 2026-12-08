package com.solesonic.model.media;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.ZonedDateTime;
import java.util.UUID;

/**
 * One generated image or video shared by its owner with one other user. Exactly one of
 * {@code generatedImageId} and {@code generatedVideoId} is set.
 */
@Entity
@Table(name = "media_share")
public class MediaShare {
    @Id
    private UUID id;

    private UUID generatedImageId;

    private UUID generatedVideoId;

    private UUID ownerUserId;

    private UUID recipientUserId;

    private ZonedDateTime created;

    public MediaKind kind() {
        return generatedImageId != null ? MediaKind.IMAGE : MediaKind.VIDEO;
    }

    public UUID mediaId() {
        return generatedImageId != null ? generatedImageId : generatedVideoId;
    }

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public UUID getGeneratedImageId() {
        return generatedImageId;
    }

    public void setGeneratedImageId(UUID generatedImageId) {
        this.generatedImageId = generatedImageId;
    }

    public UUID getGeneratedVideoId() {
        return generatedVideoId;
    }

    public void setGeneratedVideoId(UUID generatedVideoId) {
        this.generatedVideoId = generatedVideoId;
    }

    public UUID getOwnerUserId() {
        return ownerUserId;
    }

    public void setOwnerUserId(UUID ownerUserId) {
        this.ownerUserId = ownerUserId;
    }

    public UUID getRecipientUserId() {
        return recipientUserId;
    }

    public void setRecipientUserId(UUID recipientUserId) {
        this.recipientUserId = recipientUserId;
    }

    public ZonedDateTime getCreated() {
        return created;
    }

    public void setCreated(ZonedDateTime created) {
        this.created = created;
    }
}
