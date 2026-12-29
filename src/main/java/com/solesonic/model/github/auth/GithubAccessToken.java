package com.solesonic.model.github.auth;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.jspecify.annotations.NonNull;

import java.time.Duration;
import java.time.Instant;

/**
 * A user's GitHub OAuth token: the JSON GitHub's token endpoint answers with, and, with {@code issuedAt} added, what
 * is stored encrypted in {@code github_connection.token}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record GithubAccessToken(
        @JsonProperty("access_token") String accessToken,
        @JsonProperty("refresh_token") String refreshToken,
        @JsonProperty("expires_in") Integer expiresIn,
        @JsonProperty("refresh_token_expires_in") Integer refreshTokenExpiresIn,
        String scope,
        @JsonProperty("issued_at") Instant issuedAt,
        String error) {

    public GithubAccessToken issuedAt(Instant now) {
        return new GithubAccessToken(accessToken, refreshToken, expiresIn, refreshTokenExpiresIn, scope, now, null);
    }

    /**
     * How long the access token still works. Zero when it says nothing about its expiry.
     */
    public int secondsLeft(Instant now) {
        if (expiresIn == null || issuedAt == null) {
            return 0;
        }

        return (int) Math.max(0, Duration.between(now, issuedAt.plusSeconds(expiresIn)).toSeconds());
    }

    /**
     * A record's own {@code toString()} would put both tokens into any log line that reached for it.
     */
    @Override
    @NonNull
    public String toString() {
        return "GithubAccessToken[accessToken=" + redacted(accessToken)
                + ", refreshToken=" + redacted(refreshToken)
                + ", expiresIn=" + expiresIn
                + ", refreshTokenExpiresIn=" + refreshTokenExpiresIn
                + ", scope=" + scope
                + ", issuedAt=" + issuedAt
                + ", error=" + error
                + "]";
    }

    private static String redacted(String secret) {
        return secret == null ? "null" : "[redacted]";
    }
}
