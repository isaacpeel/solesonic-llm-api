package com.solesonic.service.push;

import com.solesonic.config.push.PushSettings;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Against a real Redis, since the presence rules live in its scripts: a key is never left without an
 * expiry, and never left empty.
 */
@Testcontainers(disabledWithoutDocker = true)
class PushPresenceServiceTest {
    private static final Duration TTL = Duration.ofSeconds(45);
    private static final Duration HEARTBEAT = Duration.ofSeconds(15);
    private static final PushSettings SETTINGS = new PushSettings(true, Set.of("fcm.googleapis.com"), 3, 5,
            Duration.ofSeconds(120), Duration.ofSeconds(600), TTL, HEARTBEAT);

    @Container
    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8.8.0").withExposedPorts(6379);

    private static LettuceConnectionFactory connectionFactory;
    private static ReactiveStringRedisTemplate redisTemplate;

    private final UUID userId = UUID.randomUUID();
    private final UUID chatId = UUID.randomUUID();
    private final String key = "push:presence:" + userId + ":" + chatId;

    @BeforeAll
    static void connect() {
        connectionFactory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(REDIS.getHost(), REDIS.getMappedPort(6379)));
        connectionFactory.afterPropertiesSet();
        connectionFactory.start();
        redisTemplate = new ReactiveStringRedisTemplate(connectionFactory);
    }

    @AfterAll
    static void disconnect() {
        connectionFactory.destroy();
    }

    /* Viewers are scored by the service's clock, not Redis's, so time is moved with a settable clock. */
    private static final class MovableClock extends Clock {
        private Instant now = Instant.now();

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private boolean watching(PushPresenceService service) {
        return Boolean.TRUE.equals(service.isWatching(userId, chatId).block());
    }

    private Long keyTimeToLive() {
        return redisTemplate.getExpire(key).map(Duration::toMillis).block();
    }

    @Test
    void aVisibleViewerIsWatchingAndTheKeyAlwaysExpires() {
        PushPresenceService service = new PushPresenceService(redisTemplate, SETTINGS, new MovableClock());

        service.view(userId, chatId, UUID.randomUUID()).block();

        assertThat(watching(service)).isTrue();
        assertThat(keyTimeToLive()).isPositive().isLessThanOrEqualTo(TTL.toMillis());
    }

    @Test
    void nobodyIsWatchingAChatNoViewerReported() {
        PushPresenceService service = new PushPresenceService(redisTemplate, SETTINGS, new MovableClock());

        assertThat(watching(service)).isFalse();
        assertThat(redisTemplate.hasKey(key).block()).isFalse();
    }

    @Test
    void theLastViewerLeavingDeletesTheKey() {
        PushPresenceService service = new PushPresenceService(redisTemplate, SETTINGS, new MovableClock());
        UUID phone = UUID.randomUUID();
        UUID laptop = UUID.randomUUID();

        service.view(userId, chatId, phone).block();
        service.view(userId, chatId, laptop).block();
        service.leave(userId, chatId, phone).block();

        assertThat(watching(service)).isTrue();

        service.leave(userId, chatId, laptop).block();

        assertThat(watching(service)).isFalse();
        assertThat(redisTemplate.hasKey(key).block()).isFalse();
    }

    @Test
    void leavingAChatNobodyViewsCreatesNothing() {
        PushPresenceService service = new PushPresenceService(redisTemplate, SETTINGS, new MovableClock());

        service.leave(userId, chatId, UUID.randomUUID()).block();

        assertThat(redisTemplate.hasKey(key).block()).isFalse();
    }

    @Test
    void aViewerThatStopsReportingLapsesAndIsCleanedUp() {
        MovableClock clock = new MovableClock();
        PushPresenceService service = new PushPresenceService(redisTemplate, SETTINGS, clock);

        service.view(userId, chatId, UUID.randomUUID()).block();
        clock.advance(TTL.plusSeconds(1));

        assertThat(watching(service)).isFalse();
        assertThat(redisTemplate.hasKey(key).block()).isFalse();
    }

    @Test
    void aHeartbeatKeepsTheViewerWatchingPastTheFirstWindow() {
        MovableClock clock = new MovableClock();
        PushPresenceService service = new PushPresenceService(redisTemplate, SETTINGS, clock);
        UUID viewer = UUID.randomUUID();

        service.view(userId, chatId, viewer).block();
        clock.advance(HEARTBEAT);
        service.view(userId, chatId, viewer).block();
        clock.advance(TTL.minus(HEARTBEAT).plusSeconds(1));

        assertThat(watching(service)).isTrue();
        assertThat(redisTemplate.opsForZSet().size(key).block()).isEqualTo(1);
    }

    @Test
    void aNewViewerSweepsOutLapsedOnes() {
        MovableClock clock = new MovableClock();
        PushPresenceService service = new PushPresenceService(redisTemplate, SETTINGS, clock);

        service.view(userId, chatId, UUID.randomUUID()).block();
        clock.advance(TTL.plusSeconds(1));
        service.view(userId, chatId, UUID.randomUUID()).block();

        assertThat(redisTemplate.opsForZSet().size(key).block()).isEqualTo(1);
    }

    @Test
    void anUnreachableRedisCountsAsUnwatched() {
        LettuceConnectionFactory deadFactory = new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1", 1));
        deadFactory.afterPropertiesSet();
        deadFactory.start();

        try {
            PushPresenceService service = new PushPresenceService(new ReactiveStringRedisTemplate(deadFactory), SETTINGS, new MovableClock());

            assertThat(service.isWatching(userId, chatId).block(Duration.ofSeconds(30))).isFalse();
        } finally {
            deadFactory.destroy();
        }
    }
}
