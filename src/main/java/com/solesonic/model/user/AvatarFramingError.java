package com.solesonic.model.user;

/**
 * @param message user-safe text saying why the photo could not be framed
 */
public record AvatarFramingError(String message) {
}
