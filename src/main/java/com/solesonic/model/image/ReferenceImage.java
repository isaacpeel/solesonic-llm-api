package com.solesonic.model.image;

/**
 * An image sent to the image service to be edited or to guide a generation: one the user attached, or one generated
 * earlier in the chat ({@link PreviousImage}).
 */
public interface ReferenceImage {

    String getContentType();

    byte[] getFileData();
}
