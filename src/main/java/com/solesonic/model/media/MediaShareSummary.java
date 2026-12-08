package com.solesonic.model.media;

import java.time.ZonedDateTime;
import java.util.UUID;

/**
 * A share as its owner or its recipient sees it. Carries what is needed to show the item, never its
 * prompt: the owner shared the picture, not what they asked for.
 *
 * @param sharedByMe   whether the caller is the owner rather than the recipient
 * @param seconds      the clip's length; null for an image
 * @param size         the clip's resolution, such as {@code 1280x720}; null for an image
 * @param contentUrl   context-relative path of the bytes, readable by the owner and the recipient only
 * @param thumbnailUrl context-relative path of a video's still; null for an image
 */
public record MediaShareSummary(UUID shareId,
                                MediaKind kind,
                                UUID mediaId,
                                String ownerUsername,
                                String recipientUsername,
                                boolean sharedByMe,
                                String name,
                                String contentType,
                                Integer width,
                                Integer height,
                                Integer seconds,
                                String size,
                                Long fileSizeBytes,
                                ZonedDateTime mediaCreated,
                                ZonedDateTime created,
                                String contentUrl,
                                String thumbnailUrl) {
}
