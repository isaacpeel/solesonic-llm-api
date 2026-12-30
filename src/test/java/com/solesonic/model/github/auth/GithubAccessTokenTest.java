package com.solesonic.model.github.auth;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class GithubAccessTokenTest {

    private static final Instant ISSUED = Instant.parse("2026-01-01T00:00:00Z");
    private static final GithubAccessToken TOKEN = new GithubAccessToken("gho_access-secret", "ghr_refresh-secret",
            28800, 15897600, "repo", ISSUED, null);

    @Test
    void toStringRedactsBothTokens() {
        assertThat(TOKEN.toString())
                .doesNotContain("secret", "gho_", "ghr_")
                .contains("accessToken=[redacted]", "refreshToken=[redacted]", "scope=repo");
    }

    @Test
    void survivesTheRoundTripToStorage() {
        JsonMapper jsonMapper = JsonMapper.builder().build();

        assertThat(jsonMapper.readValue(jsonMapper.writeValueAsBytes(TOKEN), GithubAccessToken.class)).isEqualTo(TOKEN);
    }

    @Test
    void countsTheSecondsLeft() {
        assertThat(TOKEN.secondsLeft(ISSUED.plusSeconds(28000))).isEqualTo(800);
        assertThat(TOKEN.secondsLeft(ISSUED.plusSeconds(90000))).isZero();
    }

    @Test
    void aTokenWithoutAnExpiryHasNoTimeLeft() {
        assertThat(new GithubAccessToken("a", "r", null, null, "repo", ISSUED, null).secondsLeft(ISSUED)).isZero();
    }
}
