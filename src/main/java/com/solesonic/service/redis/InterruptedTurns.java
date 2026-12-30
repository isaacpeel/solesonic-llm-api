package com.solesonic.service.redis;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * Finishes the turns that a restart cut off, so their readers get an ending instead of waiting for one. It runs before the
 * web server starts: until then no turn of this process can be among them.
 */
@Component
public class InterruptedTurns implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(InterruptedTurns.class);

    private static final Duration LIMIT = Duration.ofSeconds(10);

    private final RunningTurns runningTurns;
    private final RedisStreamingChatService redisStreamingChatService;
    private volatile boolean running;

    public InterruptedTurns(RunningTurns runningTurns, RedisStreamingChatService redisStreamingChatService) {
        this.runningTurns = runningTurns;
        this.redisStreamingChatService = redisStreamingChatService;
    }

    @Override
    public void start() {
        running = true;

        try {
            List<RunningTurn> interrupted = runningTurns.all().collectList().block(LIMIT);

            if (interrupted != null) {
                interrupted.forEach(this::finish);
            }
        } catch (RuntimeException failure) {
            //Never a reason not to start.
            log.error("Could not look for turns cut off by the restart", failure);
        }
    }

    private void finish(RunningTurn turn) {
        try {
            redisStreamingChatService.finishInterrupted(turn)
                    .then(runningTurns.forget(turn.runId()))
                    .block(LIMIT);
        } catch (RuntimeException failure) {
            log.error("Could not finish the interrupted run {} of chat {}", turn.runId(), turn.chatId(), failure);
        }
    }

    @Override
    public void stop() {
        runningTurns.stopping();
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** Before the web server, which starts in one of the last phases, and stopped after it. */
    @Override
    public int getPhase() {
        return 1000;
    }
}
