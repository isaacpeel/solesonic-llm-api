package com.solesonic.model.pipeline;

/** One agent's workflow in a run, with Woodpecker's own state for it. */
public record PipelineAgentState(String name, String state) {
}
