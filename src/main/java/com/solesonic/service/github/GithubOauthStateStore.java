package com.solesonic.service.github;

import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

/**
 * The consents in progress: {@code github:oauth:state:<state>} holds who started one and its PKCE verifier, for 10
 * minutes. Taking a state deletes it, so each one works once.
 */
@Component
public class GithubOauthStateStore {
    static final String KEY_PREFIX = "github:oauth:state:";
    static final Duration TTL = Duration.ofMinutes(10);

    private static final int RANDOM_BYTES = 32;

    public record Consent(UUID userId, String codeVerifier) {
    }

    public record IssuedState(String state, String codeVerifier) {
    }

    private final SecureRandom secureRandom = new SecureRandom();
    private final ReactiveStringRedisTemplate redisTemplate;
    private final JsonMapper jsonMapper;

    public GithubOauthStateStore(ReactiveStringRedisTemplate redisTemplate, JsonMapper jsonMapper) {
        this.redisTemplate = redisTemplate;
        this.jsonMapper = jsonMapper;
    }

    public IssuedState issue(UUID userId) {
        IssuedState issuedState = new IssuedState(random(), random());

        redisTemplate.opsForValue()
                .set(KEY_PREFIX + issuedState.state(),
                        jsonMapper.writeValueAsString(new Consent(userId, issuedState.codeVerifier())), TTL)
                .block();

        return issuedState;
    }

    /**
     * Empty when the state was never issued, has expired or was already taken.
     */
    public Optional<Consent> take(String state) {
        return redisTemplate.opsForValue()
                .getAndDelete(KEY_PREFIX + state)
                .map(consent -> jsonMapper.readValue(consent, Consent.class))
                .blockOptional();
    }

    private String random() {
        byte[] bytes = new byte[RANDOM_BYTES];
        secureRandom.nextBytes(bytes);

        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
