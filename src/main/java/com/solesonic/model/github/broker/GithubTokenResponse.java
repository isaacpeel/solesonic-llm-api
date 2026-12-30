package com.solesonic.model.github.broker;

import org.jspecify.annotations.NonNull;

import java.time.ZonedDateTime;
import java.util.UUID;

/**
 * @param expiresInSeconds how long the token still works, counted from {@code issuedAt}, the time of this answer
 */
public record GithubTokenResponse(String accessToken, int expiresInSeconds, ZonedDateTime issuedAt, UUID userId) {

    @Override
    @NonNull
    public String toString() {
        return "GithubTokenResponse[accessToken=[redacted], expiresInSeconds=" + expiresInSeconds
                + ", issuedAt=" + issuedAt + ", userId=" + userId + "]";
    }
}
