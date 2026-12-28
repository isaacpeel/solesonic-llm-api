package com.solesonic.model.image;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

/**
 * A stored image and its provenance. Doubles as the terminal {@code complete} frame of an explicit
 * generation, as the image reference carried on a chat turn, and as the body of the metadata
 * endpoint — a client reloading history needs exactly what a client watching the generation was
 * given.
 * <p>
 * The bytes are not here: they are fetched separately from {@code imageUrl}, which is what keeps a
 * conversation's history a few hundred bytes per image rather than a couple of megabytes.
 * <p>
 * {@code prompt} and {@code seed} together are the provenance record — without them a stored image
 * is an orphan, and no one can say which image a support ticket is about. Every field the image
 * server reports is nullable: the tool returns its metadata as a human-readable text block, and a
 * field this API failed to parse is worth losing quietly rather than failing a generation over.
 *
 * @param username      the owner's username, filled in only on the {@code image-admin} listing and
 *                      null everywhere else
 * @param chatMessageId the assistant turn this image belongs to, or null for an explicit generation
 *                      or one whose turn has not been written yet
 * @param name          a display name the owner has set, distinct from {@code prompt}. Null until
 *                      renamed
 * @param referenceAttachmentIds the chat attachments the image was guided by, in slot order; empty
 *                      for a prompt-only generation. The attachments themselves may since have been
 *                      deleted with their chat
 * @param contentType   the image's MIME type, such as {@code image/png}
 */
public record GeneratedImageSummary(UUID imageId,
                                    UUID userId,
                                    String username,
                                    UUID chatMessageId,
                                    String imageUrl,
                                    String name,
                                    String prompt,
                                    String model,
                                    Long seed,
                                    Integer width,
                                    Integer height,
                                    Integer steps,
                                    Double elapsedSeconds,
                                    long fileSizeBytes,
                                    ZonedDateTime created,
                                    List<UUID> referenceAttachmentIds,
                                    String contentType) implements ImageGenerationEvent {

    public GeneratedImageSummary {
        referenceAttachmentIds = referenceAttachmentIds == null ? List.of() : List.copyOf(referenceAttachmentIds);
    }

    /**
     * Without the owner's username, which comes from another table: the shape the JPQL constructor
     * expressions select.
     */
    public GeneratedImageSummary(UUID imageId,
                                 UUID userId,
                                 UUID chatMessageId,
                                 String imageUrl,
                                 String name,
                                 String prompt,
                                 String model,
                                 Long seed,
                                 Integer width,
                                 Integer height,
                                 Integer steps,
                                 Double elapsedSeconds,
                                 long fileSizeBytes,
                                 ZonedDateTime created,
                                 List<UUID> referenceAttachmentIds,
                                 String contentType) {
        this(imageId, userId, null, chatMessageId, imageUrl, name, prompt, model, seed,
                width, height, steps, elapsedSeconds, fileSizeBytes, created, referenceAttachmentIds, contentType);
    }

    /**
     * Fills in the URL on a summary built by a JPQL constructor expression, which can select
     * columns but cannot build a path. Keeping those projections to real columns is what stops a
     * history query from loading every image's bytes.
     */
    public GeneratedImageSummary withImageUrl(String imageUrl) {
        return new GeneratedImageSummary(imageId, userId, username, chatMessageId, imageUrl, name, prompt, model, seed,
                width, height, steps, elapsedSeconds, fileSizeBytes, created, referenceAttachmentIds, contentType);
    }

    public GeneratedImageSummary withUsername(String username) {
        return new GeneratedImageSummary(imageId, userId, username, chatMessageId, imageUrl, name, prompt, model, seed,
                width, height, steps, elapsedSeconds, fileSizeBytes, created, referenceAttachmentIds, contentType);
    }

    @Override
    public String eventName() {
        return COMPLETE;
    }
}
