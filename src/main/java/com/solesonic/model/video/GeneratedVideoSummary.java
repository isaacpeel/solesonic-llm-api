package com.solesonic.model.video;

import java.time.ZonedDateTime;
import java.util.UUID;

/**
 * A video and its state: the chat turn's video reference, the side-channel {@code video} event, the
 * status the client polls, and the listing entry. The clip itself is fetched from {@code contentUrl}
 * once {@code status} is {@code completed}.
 *
 * @param contentUrl    context-relative path of the MP4; usable once completed
 * @param progress      0 to 100, the share of the clip's segments rendered
 * @param errorCode     why it failed; null unless failed
 * @param errorMessage  user-safe text for {@code errorCode}
 * @param seconds       the length asked for
 * @param size          {@code WIDTHxHEIGHT} asked for
 */
public record GeneratedVideoSummary(UUID videoId,
                                    UUID userId,
                                    UUID chatId,
                                    UUID chatMessageId,
                                    String contentUrl,
                                    String prompt,
                                    String revisedPrompt,
                                    String model,
                                    VideoStatus status,
                                    int progress,
                                    VideoGenerationErrorCode errorCode,
                                    String errorMessage,
                                    int seconds,
                                    String size,
                                    Long fileSizeBytes,
                                    UUID referenceAttachmentId,
                                    UUID referenceImageId,
                                    ZonedDateTime created,
                                    ZonedDateTime completed) {
}
