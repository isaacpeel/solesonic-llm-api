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
 * @param name          the display name the owner set; null until renamed
 * @param username      the owner's username, filled in only on the {@code image-admin} listing
 * @param contentType   MIME type of the clip; null until completed
 * @param thumbnailUrl  context-relative path of a still of the clip; null until completed
 * @param thumbnailContentType MIME type of the thumbnail; null until it has first been fetched
 * @param progressMessage what the render is doing now, e.g. "Segment 2 of 6: Rendering, step 12 of 30";
 *                        only on the status the client polls, while the video is pending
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
                                    ZonedDateTime completed,
                                    String name,
                                    String username,
                                    String contentType,
                                    String thumbnailUrl,
                                    String thumbnailContentType,
                                    String progressMessage) {

    public GeneratedVideoSummary(UUID videoId, UUID userId, UUID chatId, UUID chatMessageId, String contentUrl,
                                 String prompt, String revisedPrompt, String model, VideoStatus status, int progress,
                                 VideoGenerationErrorCode errorCode, String errorMessage, int seconds, String size,
                                 Long fileSizeBytes, UUID referenceAttachmentId, UUID referenceImageId,
                                 ZonedDateTime created, ZonedDateTime completed) {
        this(videoId, userId, chatId, chatMessageId, contentUrl, prompt, revisedPrompt, model, status, progress,
                errorCode, errorMessage, seconds, size, fileSizeBytes, referenceAttachmentId, referenceImageId,
                created, completed, null, null, null, null, null, null);
    }

    public GeneratedVideoSummary withUsername(String username) {
        return new GeneratedVideoSummary(videoId, userId, chatId, chatMessageId, contentUrl, prompt, revisedPrompt,
                model, status, progress, errorCode, errorMessage, seconds, size, fileSizeBytes, referenceAttachmentId,
                referenceImageId, created, completed, name, username, contentType, thumbnailUrl, thumbnailContentType,
                progressMessage);
    }

    public GeneratedVideoSummary withLiveProgress(int liveProgress, String liveProgressMessage) {
        return new GeneratedVideoSummary(videoId, userId, chatId, chatMessageId, contentUrl, prompt, revisedPrompt,
                model, status, liveProgress, errorCode, errorMessage, seconds, size, fileSizeBytes, referenceAttachmentId,
                referenceImageId, created, completed, name, username, contentType, thumbnailUrl, thumbnailContentType,
                liveProgressMessage);
    }
}
