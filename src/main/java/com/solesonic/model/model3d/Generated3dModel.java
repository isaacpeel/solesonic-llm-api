package com.solesonic.model.model3d;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.ZonedDateTime;
import java.util.UUID;

/**
 * Which message of which chat a printable 3D model belongs to. The model itself, its files and its state are kept by
 * solesonic-3d-generation, under the same id.
 */
@Entity
@Table(name = "generated_3d_model")
public class Generated3dModel {
    @Id
    private UUID id;

    private UUID userId;

    private UUID chatId;

    /**
     * The assistant turn it belongs to. Null until that message is written: a model exists before its message does.
     */
    private UUID chatMessageId;

    private ZonedDateTime created;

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

    public UUID getChatId() {
        return chatId;
    }

    public void setChatId(UUID chatId) {
        this.chatId = chatId;
    }

    public UUID getChatMessageId() {
        return chatMessageId;
    }

    public void setChatMessageId(UUID chatMessageId) {
        this.chatMessageId = chatMessageId;
    }

    public ZonedDateTime getCreated() {
        return created;
    }

    public void setCreated(ZonedDateTime created) {
        this.created = created;
    }
}
