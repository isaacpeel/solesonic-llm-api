package com.solesonic.model.user;

/**
 * @param image the photo to frame, padded by the client to 1000 by 1000 pixels, as a base64 data URL
 *              (png, jpeg or webp, at most 2 MB decoded)
 */
public record AvatarFramingRequest(String image) {
}
