package com.solesonic.model.memory;

import java.util.List;

/**
 * The memory model's reply when asked to categorise memories. Nothing here is trusted: the ids are
 * text so that one malformed id does not make the whole reply unreadable, and {@code
 * MemoryCategoryService} checks every id and path.
 */
public record MemoryCategorisation(List<CategorisedMemory> memories) {

    public record CategorisedMemory(String id, List<String> categories) {
    }
}
