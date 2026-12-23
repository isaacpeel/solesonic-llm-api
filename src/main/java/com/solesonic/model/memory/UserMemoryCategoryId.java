package com.solesonic.model.memory;

import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

public class UserMemoryCategoryId implements Serializable {
    private UUID memoryId;

    private String path;

    public UUID getMemoryId() {
        return memoryId;
    }

    public String getPath() {
        return path;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }

        if (!(other instanceof UserMemoryCategoryId that)) {
            return false;
        }

        return Objects.equals(memoryId, that.memoryId) && Objects.equals(path, that.path);
    }

    @Override
    public int hashCode() {
        return Objects.hash(memoryId, path);
    }
}
