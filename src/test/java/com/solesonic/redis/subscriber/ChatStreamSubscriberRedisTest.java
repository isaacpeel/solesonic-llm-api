package com.solesonic.redis.subscriber;

import com.solesonic.config.JacksonConfig;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.codec.ServerSentEvent;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
class ChatStreamSubscriberRedisTest {

    private static final String MESSAGE_ID = "message-1";

    @Container
    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8.8.0").withExposedPorts(6379);

    private static LettuceConnectionFactory connectionFactory;
    private static ReactiveStringRedisTemplate redisTemplate;
    private static ChatStreamSubscriber subscriber;

    @BeforeAll
    static void connect() {
        connectionFactory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(REDIS.getHost(), REDIS.getMappedPort(6379)));
        connectionFactory.afterPropertiesSet();
        connectionFactory.start();
        redisTemplate = new ReactiveStringRedisTemplate(connectionFactory);
        subscriber = new ChatStreamSubscriber(redisTemplate, new JacksonConfig().jsonMapper(), 1L, 15L);
    }

    @AfterAll
    static void disconnect() {
        connectionFactory.destroy();
    }

    private static String newStreamKey() {
        return "chat:" + UUID.randomUUID() + ":" + UUID.randomUUID();
    }

    private static RecordId add(String streamKey, String type, String payload) {
        return redisTemplate.opsForStream()
                .add(StreamRecords.string(Map.of("type", type, "payload", payload)).withStreamKey(streamKey))
                .block();
    }

    private static RecordId addDelta(String streamKey, String delta) {
        return add(streamKey, "TEXT_MESSAGE_CONTENT",
                "{\"type\":\"TEXT_MESSAGE_CONTENT\",\"messageId\":\"" + MESSAGE_ID + "\",\"delta\":\"" + delta + "\"}");
    }

    @Test
    void replaysAFinishedTurnAsAFewFramesAndCloses() {
        String streamKey = newStreamKey();
        RecordId cursor = add(streamKey, "CUSTOM", "{}");
        add(streamKey, "TEXT_MESSAGE_START", "{}");

        for (int index = 0; index < 400; index++) {
            addDelta(streamKey, "w" + index + " ");
        }

        RecordId lastDelta = addDelta(streamKey, "end");
        add(streamKey, "TEXT_MESSAGE_END", "{}");
        RecordId runFinished = add(streamKey, "RUN_FINISHED", "{}");

        List<ServerSentEvent<?>> replayed = subscriber.subscribe(streamKey, cursor.getValue())
                .collectList()
                .block(Duration.ofSeconds(10));

        assertThat(replayed).extracting(ServerSentEvent::event)
                .containsExactly("TEXT_MESSAGE_START", "TEXT_MESSAGE_CONTENT", "TEXT_MESSAGE_END", "RUN_FINISHED");
        assertThat(replayed.get(1).id()).isEqualTo(lastDelta.getValue());
        assertThat((String) replayed.get(1).data()).contains("\"delta\":\"w0 w1 ").endsWith("w399 end\"}");
        assertThat(replayed.getLast().id()).isEqualTo(runFinished.getValue());
    }

    @Test
    void continuesLiveFromTheBacklogsLastFrameWhenTheTurnIsStillRunning() {
        String streamKey = newStreamKey();
        RecordId cursor = add(streamKey, "RUN_STARTED", "{}");
        addDelta(streamKey, "already ");
        addDelta(streamKey, "written ");

        Flux<ServerSentEvent<?>> resumed = subscriber.subscribe(streamKey, cursor.getValue())
                .filter(serverSentEvent -> serverSentEvent.event() != null);

        List<ServerSentEvent<?>> received = resumed
                .publishOn(Schedulers.boundedElastic())
                .doOnNext(serverSentEvent -> {
                    if ("TEXT_MESSAGE_CONTENT".equals(serverSentEvent.event()) && ((String) serverSentEvent.data()).contains("written")) {
                        addDelta(streamKey, "live");
                        add(streamKey, "RUN_FINISHED", "{}");
                    }
                })
                .collectList()
                .block(Duration.ofSeconds(10));

        assertThat(received).extracting(ServerSentEvent::event)
                .containsExactly("TEXT_MESSAGE_CONTENT", "TEXT_MESSAGE_CONTENT", "RUN_FINISHED");
        assertThat((String) received.get(0).data()).contains("\"delta\":\"already written \"");
        assertThat((String) received.get(1).data()).contains("\"delta\":\"live\"");
    }

    @Test
    void waitsForTheFirstFrameWhenNothingFollowsTheCursor() {
        String streamKey = newStreamKey();
        RecordId cursor = add(streamKey, "RUN_STARTED", "{}");

        Flux<ServerSentEvent<?>> resumed = subscriber.subscribe(streamKey, cursor.getValue())
                .filter(serverSentEvent -> serverSentEvent.event() != null);

        List<ServerSentEvent<?>> received = resumed
                .doOnSubscribe(_ -> Mono.delay(Duration.ofMillis(300), Schedulers.boundedElastic())
                        .subscribe(_ -> add(streamKey, "RUN_FINISHED", "{}")))
                .collectList()
                .block(Duration.ofSeconds(10));

        assertThat(received).extracting(ServerSentEvent::event).containsExactly("RUN_FINISHED");
    }
}
