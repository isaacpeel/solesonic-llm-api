package com.solesonic.model.image;

import java.util.UUID;

/**
 * The latest image generated on an earlier turn of a chat, sent back to the image service so it can be changed.
 */
@SuppressWarnings("ArrayRecordComponent")
public record PreviousImage(UUID imageId, String contentType, byte[] imageData) implements ReferenceImage {

    @Override
    public String getContentType() {
        return contentType;
    }

    @Override
    public byte[] getFileData() {
        return imageData;
    }
}
