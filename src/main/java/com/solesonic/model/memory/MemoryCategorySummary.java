package com.solesonic.model.memory;

import java.util.Set;

/**
 * One category across every user. {@code kinds} are the kinds of the memories in exactly this
 * category, empty when none is; {@code adminAdded} is whether an administrator added it.
 */
public record MemoryCategorySummary(String path, Set<MemoryKind> kinds, boolean adminAdded) {
}
