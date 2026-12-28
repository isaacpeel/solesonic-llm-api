package com.solesonic.service.redis;

import reactor.core.publisher.Mono;

import java.util.UUID;

/**
 * What a route adds around a run. {@link #started} runs once the user message is saved and
 * {@code RUN_STARTED} published, just before the run itself begins, and must neither block nor throw.
 * {@link #beforeTerminal} may publish frames of its own ahead
 * of the terminal one and can never fail the run: an error there is logged and the terminal frame
 * goes out regardless. {@link #afterTerminal} runs once the terminal frame is published, and
 * {@link #finished} once the run is over by any path, an interrupted one included.
 */
public interface TurnHooks {

    default void started(UUID runId, UUID userMessageId) {
    }

    Mono<Void> beforeTerminal(UUID runId, TurnOutcome outcome);

    void afterTerminal(UUID runId, TurnOutcome outcome);

    void finished(UUID runId);
}
