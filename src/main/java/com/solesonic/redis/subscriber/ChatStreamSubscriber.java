package com.solesonic.redis.subscriber;

import com.agui.community.core.event.EventType;
import com.agui.community.core.event.TextMessageContentEvent;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.solesonic.redis.model.StreamEventId;
import com.solesonic.redis.model.TerminalEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.stream.StreamReceiver;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

@Service
public class ChatStreamSubscriber {
    private static final Logger log = LoggerFactory.getLogger(ChatStreamSubscriber.class);
    private static final String KEEPALIVE_COMMENT = "keepalive";

    private final ReactiveStringRedisTemplate redisTemplate;
    private final JsonMapper jsonMapper;
    private final Duration readTimeout;
    private final Duration keepaliveInterval;

    public ChatStreamSubscriber(ReactiveStringRedisTemplate redisTemplate,
                                JsonMapper jsonMapper,
                                @Value("${redis.stream.read-timeout-seconds:5}") long readTimeoutSeconds,
                                @Value("${redis.stream.keepalive-seconds:15}") long keepaliveSeconds) {
        this.redisTemplate = redisTemplate;
        this.jsonMapper = jsonMapper;
        this.readTimeout = Duration.ofSeconds(readTimeoutSeconds);
        this.keepaliveInterval = Duration.ofSeconds(keepaliveSeconds);
    }

    public Flux<ServerSentEvent<?>> subscribe(String streamKey, String lastEventId) {
        return withKeepalive(backlogThenLive(streamKey, lastEventId));
    }

    /**
     * Frames already written when a reader arrives go out as one read, with consecutive text deltas of
     * a message merged into one frame. A resuming phone otherwise gets a finished answer one token-sized
     * frame at a time, hundreds of them, and the network turns each into its own round trip. The merged
     * frame carries the id of the last frame it covers, so the resume cursor is unchanged. Whatever is
     * written after the backlog is read is streamed live, frame by frame, as before.
     * <p>
     * A reader without a cursor wants the current run. The buffer also holds the chat's earlier runs, and
     * replaying those would end the response at the first one's terminal frame.
     */
    private Flux<ServerSentEvent<?>> backlogThenLive(String streamKey, String lastEventId) {
        return redisTemplate.<String, String>opsForStream()
                .range(streamKey, backlogRange(lastEventId))
                .map(this::toServerSentEvent)
                .collectList()
                .map(frames -> isFromBeginning(lastEventId) ? latestRun(frames) : frames)
                .flatMapMany(backlogFrames -> {
                    if (backlogFrames.isEmpty()) {
                        return receive(streamKey, lastEventId);
                    }

                    List<ServerSentEvent<?>> backlog = coalesceTextDeltas(backlogFrames);
                    ServerSentEvent<?> lastFrame = backlog.getLast();

                    if (TerminalEvents.isTerminal(lastFrame.event())) {
                        return Flux.fromIterable(backlog);
                    }

                    return Flux.fromIterable(backlog).concatWith(receive(streamKey, lastFrame.id()));
                });
    }

    private static Range<String> backlogRange(String lastEventId) {
        if (isFromBeginning(lastEventId)) {
            return Range.unbounded();
        }

        return Range.rightUnbounded(Range.Bound.exclusive(lastEventId.trim()));
    }

    private static boolean isFromBeginning(String lastEventId) {
        return lastEventId == null || lastEventId.isBlank() || StreamEventId.isBeginning(lastEventId.trim());
    }

    /**
     * The frames from the last {@code RUN_STARTED} on, or all of them if it has been trimmed away.
     */
    static List<ServerSentEvent<?>> latestRun(List<ServerSentEvent<?>> frames) {
        for (int index = frames.size() - 1; index > 0; index--) {
            if (EventType.RUN_STARTED.value().equals(frames.get(index).event())) {
                return frames.subList(index, frames.size());
            }
        }

        return frames;
    }

    List<ServerSentEvent<?>> coalesceTextDeltas(List<ServerSentEvent<?>> frames) {
        List<ServerSentEvent<?>> coalesced = new ArrayList<>(frames.size());
        String pendingMessageId = null;
        String pendingLastId = null;
        StringBuilder pendingDelta = new StringBuilder();

        for (ServerSentEvent<?> frame : frames) {
            TextDelta textDelta = readTextDelta(frame);

            if (textDelta != null && textDelta.messageId().equals(pendingMessageId)) {
                pendingDelta.append(textDelta.delta());
                pendingLastId = frame.id();
                continue;
            }

            if (pendingMessageId != null) {
                coalesced.add(textContentFrame(pendingLastId, pendingMessageId, pendingDelta.toString()));
                pendingMessageId = null;
                pendingDelta.setLength(0);
            }

            if (textDelta != null) {
                pendingMessageId = textDelta.messageId();
                pendingLastId = frame.id();
                pendingDelta.append(textDelta.delta());
                continue;
            }

            coalesced.add(frame);
        }

        if (pendingMessageId != null) {
            coalesced.add(textContentFrame(pendingLastId, pendingMessageId, pendingDelta.toString()));
        }

        return coalesced;
    }

    private TextDelta readTextDelta(ServerSentEvent<?> frame) {
        if (!EventType.TEXT_MESSAGE_CONTENT.value().equals(frame.event()) || !(frame.data() instanceof String payload)) {
            return null;
        }

        try {
            TextDelta textDelta = jsonMapper.readValue(payload, TextDelta.class);

            return textDelta.messageId() != null && textDelta.delta() != null ? textDelta : null;
        } catch (JacksonException jacksonException) {
            log.debug("Text frame {} could not be read for merging; sending it as it is", frame.id());

            return null;
        }
    }

    private ServerSentEvent<?> textContentFrame(String id, String messageId, String delta) {
        return ServerSentEvent.builder()
                .id(id)
                .event(EventType.TEXT_MESSAGE_CONTENT.value())
                .data(jsonMapper.writeValueAsString(new TextMessageContentEvent(messageId, delta)))
                .build();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record TextDelta(String messageId, String delta) {
    }

    /**
     * {@link #subscribe} that carries on past every terminal frame: a reader of a stream that several
     * runs write to in turn, such as a shared session every participant watches. It ends only when
     * the reader goes.
     */
    public Flux<ServerSentEvent<?>> follow(String streamKey, String lastEventId) {
        return opened(receive(streamKey, lastEventId));
    }

    /**
     * Starts with a keepalive, so the response is committed the moment the reader connects. Without
     * it a quiet stream sends nothing, headers included, until the first keepalive is due, and a
     * reader cannot tell a connected stream from one still being opened.
     */
    Flux<ServerSentEvent<?>> opened(Flux<ServerSentEvent<?>> events) {
        return keepalive(events).startWith(keepaliveComment());
    }

    private Flux<ServerSentEvent<?>> receive(String streamKey, String lastEventId) {
        StreamOffset<String> offset = resolveOffset(streamKey, lastEventId);

        log.debug("Subscribing to stream {} from offset {}", streamKey, offset);

        StreamReceiver.StreamReceiverOptions<String, MapRecord<String, String, String>> receiverOptions =
                StreamReceiver.StreamReceiverOptions.builder()
                        .pollTimeout(readTimeout)
                        .build();

        StreamReceiver<String, MapRecord<String, String, String>> receiver =
                StreamReceiver.create(redisTemplate.getConnectionFactory(), receiverOptions);

        return Flux.from(receiver.receive(offset))
                .map(this::toServerSentEvent);
    }

    /**
     * Puts bytes on the wire while a turn is thinking.
     * <p>
     * Between the model call starting and its first token there is nothing to send, and a
     * {@code text/event-stream} carrying zero bytes is the first thing a mobile radio, a load
     * balancer or a proxy reaps. An SSE comment costs nothing, is dropped by any spec-compliant
     * parser, and is the difference between a backgrounded phone resuming a turn and losing it.
     * <p>
     * Idle-triggered rather than unconditional: a turn already emitting chunks needs no help.
     * Keepalives deliberately carry no {@code id:} — they are not frames, and must not move a
     * client's resume cursor.
     */
    Flux<ServerSentEvent<?>> withKeepalive(Flux<ServerSentEvent<?>> events) {
        //takeUntil on the merged flux, so the terminal frame both reaches the client and cancels the
        //interval. Left on the events flux alone, a finished turn would hold the response open.
        return keepalive(events)
                .takeUntil(serverSentEvent -> TerminalEvents.isTerminal(serverSentEvent.event()));
    }

    private Flux<ServerSentEvent<?>> keepalive(Flux<ServerSentEvent<?>> events) {
        AtomicLong lastFrameNanos = new AtomicLong(System.nanoTime());

        Flux<ServerSentEvent<?>> tracked = events
                .doOnNext(_ -> lastFrameNanos.set(System.nanoTime()));

        Flux<ServerSentEvent<?>> keepalives = Flux.interval(keepaliveInterval, keepaliveInterval)
                .filter(_ -> System.nanoTime() - lastFrameNanos.get() >= keepaliveInterval.toNanos())
                .doOnNext(_ -> lastFrameNanos.set(System.nanoTime()))
                .map(_ -> keepaliveComment());

        return tracked.mergeWith(keepalives);
    }

    private static ServerSentEvent<?> keepaliveComment() {
        return ServerSentEvent.builder().comment(KEEPALIVE_COMMENT).build();
    }

    private StreamOffset<String> resolveOffset(String streamKey, String lastEventId) {
        if (lastEventId != null && !lastEventId.isBlank()) {
            log.debug("Resuming stream {} from last event id {}", streamKey, lastEventId);

            return StreamOffset.create(streamKey, ReadOffset.from(lastEventId));
        }

        return StreamOffset.create(streamKey, ReadOffset.from("0"));
    }

    private ServerSentEvent<?> toServerSentEvent(MapRecord<String, String, String> record) {
        String redisRecordId = record.getId().getValue();
        String eventType = record.getValue().getOrDefault("type", "chunk");
        String payload = record.getValue().getOrDefault("payload", "");

        return ServerSentEvent.builder()
                .id(redisRecordId)
                .event(eventType)
                .data(payload)
                .build();
    }
}
