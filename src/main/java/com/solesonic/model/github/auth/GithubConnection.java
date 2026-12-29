package com.solesonic.model.github.auth;

import java.util.UUID;

public record GithubConnection(UUID userId, String login, GithubAccessToken token) {
}
