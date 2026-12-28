package com.solesonic.model.memory;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;

import java.util.UUID;

/**
 * One category of one memory. Mapped only so the admin listing can filter by it in a query;
 * {@code MemoryCategoryRepository} does every read and write of the table.
 */
@Entity
@IdClass(UserMemoryCategoryId.class)
public class UserMemoryCategory {
    @Id
    private UUID memoryId;

    @Id
    private String path;

    private UUID userId;

    public UUID getMemoryId() {
        return memoryId;
    }

    public String getPath() {
        return path;
    }

    public UUID getUserId() {
        return userId;
    }
}
