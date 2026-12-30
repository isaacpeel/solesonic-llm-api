package com.solesonic.service.redis;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;

/**
 * The turns being answered, in Redis, so that a restart doesn't forget them. What is still here when the application starts
 * was cut off by the restart ({@link InterruptedTurns}).
 */
@Component
public class RunningTurns {
    private static final Logger log = LoggerFactory.getLogger(RunningTurns.class);

    private static final String KEY = "chat:running-turns";

    private final ReactiveStringRedisTemplate redisTemplate;
    private final JsonMapper jsonMapper;
    private volatile boolean stopping;

    public RunningTurns(ReactiveStringRedisTemplate redisTemplate, JsonMapper jsonMapper) {
        this.redisTemplate = redisTemplate;
        this.jsonMapper = jsonMapper;
    }

    public Mono<Void> started(RunningTurn turn) {
        return redisTemplate.<String, String>opsForHash()
                .put(KEY, turn.runId().toString(), jsonMapper.writeValueAsString(turn))
                .then();
    }

    /**
     * Forgets a turn that is over. While the application shuts down it does nothing: a turn that ends then was usually cut
     * off, and the next start tells which ones were.
     */
    public Mono<Void> finished(UUID runId) {
        return stopping ? Mono.empty() : forget(runId);
    }

    Mono<Void> forget(UUID runId) {
        return redisTemplate.<String, String>opsForHash().remove(KEY, runId.toString()).then();
    }

    Flux<RunningTurn> all() {
        return redisTemplate.<String, String>opsForHash().entries(KEY)
                .concatMap(entry -> {
                    try {
                        return Mono.just(jsonMapper.readValue(entry.getValue(), RunningTurn.class));
                    } catch (JacksonException unreadable) {
                        log.warn("Dropping the unreadable running turn {}", entry.getKey());
                        return forget(UUID.fromString(entry.getKey())).then(Mono.empty());
                    }
                });
    }

    void stopping() {
        stopping = true;
    }
}
