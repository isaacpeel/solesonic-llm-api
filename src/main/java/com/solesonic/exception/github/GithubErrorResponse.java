package com.solesonic.exception.github;

/**
 * What a client is told of a GitHub failure: a stable code to branch on, and a message safe to show a user.
 */
public record GithubErrorResponse(String code, String message) {
}
