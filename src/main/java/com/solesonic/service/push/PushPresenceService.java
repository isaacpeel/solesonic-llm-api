package com.solesonic.service.push;

import com.solesonic.config.push.PushSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * Whether the user is looking at a chat right now, which is what decides whether a push about it is
 * worth sending. Kept server-side because Chrome's {@code userVisibleOnly} contract makes a service
 * worker show every push it receives: a push cannot be silently dropped on arrival.
 * <p>
 * Only a client can tell: a chat's stream stays open while its page sits in the background, and a
 * phone keeps it open for minutes after the screen locks, so an open stream says nothing about
 * whether anyone is reading. Each client page that shows a chat therefore reports itself as a
 * viewer while it is visible, refreshing on {@link #heartbeat()}, and leaves the moment it is hidden
 * or moves to another chat. A viewer whose page vanished without leaving lapses after
 * {@link PushSettings#presenceTtl()}.
 * <p>
 * One sorted set per chat, {@code push:presence:{userId}:{chatId}}, whose members are viewer ids
 * scored by expiry. Every change is one script, so the key never exists without an expiry, and a
 * set left with no viewer is deleted rather than kept empty.
 * <p>
 * A failed check counts as unwatched, since an extra push beats a missing one.
 */
@Service
public class PushPresenceService {
    private static final Logger log = LoggerFactory.getLogger(PushPresenceService.class);
    private static final String KEY_TEMPLATE = "push:presence:%s:%s";

    /* ARGV: now, the viewer's expiry, the viewer id, the key's time to live in ms. */
    private static final RedisScript<Long> VIEW = RedisScript.of("""
            redis.call('zremrangebyscore', KEYS[1], '-inf', ARGV[1])
            redis.call('zadd', KEYS[1], ARGV[2], ARGV[3])
            redis.call('pexpire', KEYS[1], ARGV[4])
            return 1
            """, Long.class);

    /* ARGV: the viewer id. */
    private static final RedisScript<Long> LEAVE = RedisScript.of("""
            redis.call('zrem', KEYS[1], ARGV[1])
            if redis.call('zcard', KEYS[1]) == 0 then
                redis.call('del', KEYS[1])
            end
            return 1
            """, Long.class);

    /* ARGV: now. Returns the viewers left once the lapsed ones are gone. */
    private static final RedisScript<Long> VIEWERS = RedisScript.of("""
            redis.call('zremrangebyscore', KEYS[1], '-inf', ARGV[1])
            local viewers = redis.call('zcard', KEYS[1])
            if viewers == 0 then
                redis.call('del', KEYS[1])
            end
            return viewers
            """, Long.class);

    private final ReactiveStringRedisTemplate redisTemplate;
    private final PushSettings pushSettings;
    private final Clock clock;

    public PushPresenceService(ReactiveStringRedisTemplate redisTemplate, PushSettings pushSettings, Clock clock) {
        this.redisTemplate = redisTemplate;
        this.pushSettings = pushSettings;
        this.clock = clock;
    }

    /**
     * How often a visible viewer reports itself; well inside the time to live, so one late report does
     * not make the user look away.
     */
    public Duration heartbeat() {
        return pushSettings.presenceHeartbeat();
    }

    /**
     * The viewer is showing the chat, visibly, until it leaves or its report lapses.
     */
    public Mono<Void> view(UUID userId, UUID chatId, UUID viewerId) {
        long now = clock.millis();
        long timeToLiveMillis = pushSettings.presenceTtl().toMillis();

        return redisTemplate.execute(VIEW, List.of(key(userId, chatId)), List.of(
                        Long.toString(now), Long.toString(now + timeToLiveMillis), viewerId.toString(), Long.toString(timeToLiveMillis)))
                .then();
    }

    /**
     * The viewer stopped showing the chat: its page was hidden, closed or moved to another chat.
     */
    public Mono<Void> leave(UUID userId, UUID chatId, UUID viewerId) {
        return redisTemplate.execute(LEAVE, List.of(key(userId, chatId)), List.of(viewerId.toString()))
                .then();
    }

    public Mono<Boolean> isWatching(UUID userId, UUID chatId) {
        return redisTemplate.execute(VIEWERS, List.of(key(userId, chatId)), List.of(Long.toString(clock.millis())))
                .next()
                .map(viewers -> viewers > 0)
                .defaultIfEmpty(false)
                .onErrorResume(error -> {
                    log.warn("Could not read push presence for chat {}, treating it as unwatched: {}",
                            chatId, error.getClass().getSimpleName());

                    return Mono.just(false);
                });
    }

    private static String key(UUID userId, UUID chatId) {
        return KEY_TEMPLATE.formatted(userId, chatId);
    }
}
