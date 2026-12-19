package com.solesonic.redis.subscriber;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import com.solesonic.config.JacksonConfig;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(MockitoExtension.class)
class ChatStreamSubscriberTest {

    private static final JsonMapper JSON_MAPPER = new JacksonConfig().jsonMapper();

    @Mock
    private ReactiveStringRedisTemplate redisTemplate;

    private ChatStreamSubscriber subscriber() {
        return new ChatStreamSubscriber(redisTemplate, JSON_MAPPER, 5L, 1L);
    }

    private static ServerSentEvent<?> frame(String event) {
        return ServerSentEvent.builder().id("1").event(event).data("{}").build();
    }

    @Test
    void emitsKeepalivesWhileTheTurnIsSilent() {
        List<ServerSentEvent<?>> emitted = subscriber()
                .withKeepalive(Flux.never())
                .take(2)
                .collectList()
                .block(Duration.ofSeconds(10));

        assertThat(emitted).hasSize(2);
        assertThat(emitted).allSatisfy(serverSentEvent -> {
            assertThat(serverSentEvent.comment()).isEqualTo("keepalive");
            assertThat(serverSentEvent.data()).isNull();
            //A keepalive must never move a client's resume cursor.
            assertThat(serverSentEvent.id()).isNull();
        });
    }

    @Test
    void aFollowedStreamOpensWithAKeepaliveRightAway() {
        ServerSentEvent<?> first = new ChatStreamSubscriber(redisTemplate, JSON_MAPPER, 5L, 60L)
                .opened(Flux.never())
                .blockFirst(Duration.ofMillis(500));

        assertThat(first).isNotNull();
        assertThat(first.comment()).isEqualTo("keepalive");
        assertThat(first.id()).isNull();
    }

    @Test
    void staysQuietWhileFramesAreFlowing() {
        Flux<ServerSentEvent<?>> busy = Flux.interval(Duration.ofMillis(100))
                .take(12)
                .map(_ -> frame("TEXT_MESSAGE_CONTENT"));

        List<ServerSentEvent<?>> emitted = subscriber()
                .withKeepalive(busy)
                .take(Duration.ofMillis(1400))
                .collectList()
                .block(Duration.ofSeconds(10));

        assertThat(emitted).isNotEmpty();
        assertThat(emitted).noneSatisfy(serverSentEvent ->
                assertThat(serverSentEvent.comment()).isNotNull());
    }

    @Test
    void completesOnRunFinishedAndDropsAnythingAfterIt() {
        List<ServerSentEvent<?>> emitted = subscriber()
                .withKeepalive(Flux.just(frame("TEXT_MESSAGE_CONTENT"), frame("RUN_FINISHED"), frame("TEXT_MESSAGE_CONTENT")))
                .collectList()
                .block(Duration.ofSeconds(10));

        assertThat(emitted).hasSize(2);
        assertThat(emitted).last().satisfies(serverSentEvent ->
                assertThat(serverSentEvent.event()).isEqualTo("RUN_FINISHED"));
    }

    @Test
    void completesOnRunErrorWithoutWaitingForRunFinished() {
        List<ServerSentEvent<?>> emitted = subscriber()
                .withKeepalive(Flux.just(frame("TEXT_MESSAGE_CONTENT"), frame("RUN_ERROR")).concatWith(Flux.never()))
                .collectList()
                .block(Duration.ofSeconds(10));

        assertThat(emitted).last().satisfies(serverSentEvent ->
                assertThat(serverSentEvent.event()).isEqualTo("RUN_ERROR"));
    }

    private static ServerSentEvent<?> textFrame(String id, String messageId, String delta) {
        return ServerSentEvent.builder()
                .id(id)
                .event("TEXT_MESSAGE_CONTENT")
                .data("{\"type\":\"TEXT_MESSAGE_CONTENT\",\"messageId\":\"" + messageId + "\",\"delta\":\"" + delta + "\"}")
                .build();
    }

    private static ServerSentEvent<?> idFrame(String id, String event) {
        return ServerSentEvent.builder().id(id).event(event).data("{}").build();
    }

    @Test
    void mergesConsecutiveDeltasOfOneMessageUnderTheLastFramesId() {
        List<ServerSentEvent<?>> coalesced = subscriber().coalesceTextDeltas(List.of(
                idFrame("1-0", "TEXT_MESSAGE_START"),
                textFrame("2-0", "message-1", "Hel"),
                textFrame("3-0", "message-1", "lo "),
                textFrame("4-0", "message-1", "there"),
                idFrame("5-0", "TEXT_MESSAGE_END"),
                idFrame("6-0", "RUN_FINISHED")));

        assertThat(coalesced).extracting(ServerSentEvent::event)
                .containsExactly("TEXT_MESSAGE_START", "TEXT_MESSAGE_CONTENT", "TEXT_MESSAGE_END", "RUN_FINISHED");
        assertThat(coalesced.get(1).id()).isEqualTo("4-0");
        assertThat(coalesced.get(1).data())
                .isEqualTo("{\"type\":\"TEXT_MESSAGE_CONTENT\",\"messageId\":\"message-1\",\"delta\":\"Hello there\"}");
    }

    @Test
    void keepsDeltasApartAcrossOtherFramesAndMessages() {
        List<ServerSentEvent<?>> coalesced = subscriber().coalesceTextDeltas(List.of(
                textFrame("1-0", "message-1", "a"),
                idFrame("2-0", "CUSTOM"),
                textFrame("3-0", "message-1", "b"),
                textFrame("4-0", "message-2", "c")));

        assertThat(coalesced).extracting(ServerSentEvent::id).containsExactly("1-0", "2-0", "3-0", "4-0");
    }

    @Test
    void passesAnUnreadableTextFrameThroughUnchanged() {
        ServerSentEvent<?> unreadable = ServerSentEvent.builder().id("2-0").event("TEXT_MESSAGE_CONTENT").data("not json").build();

        List<ServerSentEvent<?>> coalesced = subscriber().coalesceTextDeltas(List.of(
                textFrame("1-0", "message-1", "a"),
                unreadable,
                textFrame("3-0", "message-1", "b")));

        assertThat(coalesced).extracting(ServerSentEvent::id).containsExactly("1-0", "2-0", "3-0");
        assertThat(coalesced.get(1)).isSameAs(unreadable);
    }
}
