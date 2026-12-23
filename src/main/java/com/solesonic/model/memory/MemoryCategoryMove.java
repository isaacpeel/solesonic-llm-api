package com.solesonic.model.memory;

/**
 * A category or group to rename or merge, as typed. Everything under {@code from} moves with it.
 */
public record MemoryCategoryMove(String from, String to) {
}
