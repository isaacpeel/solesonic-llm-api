package com.solesonic.model.pipeline;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * What the MCP server's {@code woodpecker_get_run} answers.
 *
 * @param id       the pipeline's Woodpecker repository ID
 * @param progress 0 to 100, the share of the run's steps that are done
 * @param activity what the run is doing, or was doing when it failed; null when it succeeded
 * @param stages   its stages in order; null while Woodpecker hasn't created them yet
 * @param next     the deploy approved to follow it; null when there is none
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record PipelineRunProgress(long id, String name, long run, String state, int progress, String activity,
                                  ZonedDateTime createdAt, ZonedDateTime finishedAt, String branch, String commit,
                                  String url, List<PipelineAgentState> agents, List<PipelineStage> stages, PipelineNext next) {

    public PipelineRunProgress withNext(PipelineNext changed) {
        return new PipelineRunProgress(id, name, run, state, progress, activity, createdAt, finishedAt, branch, commit, url,
                agents, stages, changed);
    }
}
