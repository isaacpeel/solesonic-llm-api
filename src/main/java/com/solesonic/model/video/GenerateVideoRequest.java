package com.solesonic.model.video;

import java.util.UUID;

/**
 * {@code POST /videos}: a video made outside a chat turn, such as "Animate" on a generated image.
 *
 * @param prompt           what the video should show
 * @param seconds          the length; null for the default
 * @param referenceImageId a generated image to animate (its first frame), or null
 * @param chatId           the conversation to show the video in, or null
 * @param chatMessageId    the message it belongs under (the one holding the animated image), or null
 */
public record GenerateVideoRequest(String prompt, Integer seconds, UUID referenceImageId, UUID chatId, UUID chatMessageId) {
}
