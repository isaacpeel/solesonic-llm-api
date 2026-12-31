package com.solesonic.model.pipeline;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

/**
 * A deploy run and its state: the chat turn's reference, the side-channel {@code pipeline} event and the status the client
 * polls.
 *
 * @param repositoryId the pipeline's id, which is its Woodpecker repository ID
 * @param state    Woodpecker's own: created, pending, running or blocked while it goes on, then success, failure, killed,
 *                 canceled, skipped, error or declined
 * @param activity what the run is doing, or was doing when it failed; null when it succeeded
 * @param agents   each agent's own state; null for a pipeline without agents
 * @param stages   its stages in order; null while they aren't known
 * @param next     the deploy approved to follow it; null when there is none
 */
public record PipelineRunSummary(UUID pipelineRunId, UUID chatId, UUID chatMessageId, long repositoryId, String name, long run, String state,
                                 int progress, String activity, List<PipelineAgentState> agents,
                                 List<PipelineStage> stages, String branch,
                                 String commit, String url, ZonedDateTime started, ZonedDateTime finished, PipelineNext next) {
}
