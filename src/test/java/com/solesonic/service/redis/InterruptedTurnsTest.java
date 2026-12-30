package com.solesonic.service.redis;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.ReactiveHashOperations;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

import java.time.ZonedDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InterruptedTurnsTest {

    private final Map<String, String> redis = new ConcurrentHashMap<>();
    private final ReactiveStringRedisTemplate redisTemplate = mock(ReactiveStringRedisTemplate.class);
    private final RedisStreamingChatService chatService = mock(RedisStreamingChatService.class);
    private final RunningTurns runningTurns = new RunningTurns(redisTemplate, JsonMapper.builder().build());
    private final InterruptedTurns interruptedTurns = new InterruptedTurns(runningTurns, chatService);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void redisHash() {
        ReactiveHashOperations<String, String, String> hash = mock(ReactiveHashOperations.class);
        when(redisTemplate.<String, String>opsForHash()).thenReturn(hash);
        when(hash.put(any(), any(), any())).thenAnswer(call -> Mono.fromCallable(() -> redis.put(call.getArgument(1), call.getArgument(2)) == null));
        when(hash.remove(any(), any(Object[].class))).thenAnswer(call -> Mono.fromCallable(() -> redis.remove(call.<String>getArgument(1)) == null ? 0L : 1L));
        when(hash.entries(any())).thenAnswer(_ -> Flux.fromIterable(Map.copyOf(redis).entrySet()));
    }

    private static RunningTurn turn() {
        return new RunningTurn(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), null, ZonedDateTime.now(), "trace");
    }

    @Test
    void everyTurnLeftBehindIsFinishedAndForgotten_evenWhenOneFails() {
        RunningTurn broken = turn();
        RunningTurn other = turn();
        runningTurns.started(broken).block();
        runningTurns.started(other).block();
        redis.put(UUID.randomUUID().toString(), "not json");
        when(chatService.finishInterrupted(any())).thenAnswer(call -> call.<RunningTurn>getArgument(0).runId().equals(broken.runId())
                ? Mono.error(new IllegalStateException("database")) : Mono.empty());

        interruptedTurns.start();

        verify(chatService).finishInterrupted(org.mockito.ArgumentMatchers.argThat(turn -> turn.chatId().equals(other.chatId())
                && turn.started().isEqual(other.started())));
        assertThat(redis).containsOnlyKeys(broken.runId().toString());
        assertThat(interruptedTurns.isRunning()).isTrue();
    }

    @Test
    void withoutRedisTheApplicationStillStarts() {
        when(redisTemplate.opsForHash()).thenThrow(new IllegalStateException("redis"));

        interruptedTurns.start();

        assertThat(interruptedTurns.isRunning()).isTrue();
        verify(chatService, never()).finishInterrupted(any());
    }

    @Test
    void aTurnThatEndsWhileTheApplicationStopsIsKeptForTheNextStart() {
        RunningTurn finished = turn();
        RunningTurn cutOff = turn();
        runningTurns.started(finished).block();
        runningTurns.started(cutOff).block();

        runningTurns.finished(finished.runId()).block();
        interruptedTurns.stop();
        runningTurns.finished(cutOff.runId()).block();

        assertThat(redis).containsOnlyKeys(cutOff.runId().toString());
    }
}
