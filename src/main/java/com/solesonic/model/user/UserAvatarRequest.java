package com.solesonic.model.user;

/**
 * The avatar upload body: a base64 data URI, validated server-side by
 * {@link com.solesonic.service.user.UserAvatarService} before anything is stored.
 */
public record UserAvatarRequest(String avatar) {
}