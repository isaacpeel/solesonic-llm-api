package com.solesonic.model.pipeline;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.UUID;

/**
 * The deploy approved to follow a run. The MCP server starts it once that run has succeeded.
 *
 * @param id            its pipeline's Woodpecker repository ID
 * @param run           null until it is started
 * @param message       why it wasn't started; null otherwise
 * @param pipelineRunId its own card in the chat, once it is started; never in the MCP server's answer
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record PipelineNext(long id, String name, Long run, String message, UUID pipelineRunId) {

    public boolean isWaiting() {
        return run == null && message == null;
    }
}
