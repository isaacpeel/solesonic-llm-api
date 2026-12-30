package com.solesonic.model.pipeline;

/**
 * One stage of a run, such as its build: that step of every workflow in the run.
 *
 * @param state      Woodpecker's own
 * @param done       how many of its {@code total} steps have ended
 * @param startedAt  ISO-8601 with an offset; null until it starts
 * @param finishedAt the same; null until all its steps have ended
 */
public record PipelineStage(String name, String state, int done, int total, String startedAt, String finishedAt) {
}
