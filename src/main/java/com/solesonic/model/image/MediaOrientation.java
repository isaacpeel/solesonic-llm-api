package com.solesonic.model.image;

import org.apache.commons.lang3.StringUtils;

import java.util.Locale;

/**
 * The shape of a generated image or video, as a phone is held: sideways, upright, or neither. Each has about the
 * same number of pixels, in sizes the image models draw cleanly and shapes the video service offers.
 */
public enum MediaOrientation {
    LANDSCAPE("1344x768", "1280x720"),
    PORTRAIT("768x1344", "720x1280"),
    SQUARE("1024x1024", "960x960");

    private final String imageSize;
    private final String videoSize;

    MediaOrientation(String imageSize, String videoSize) {
        this.imageSize = imageSize;
        this.videoSize = videoSize;
    }

    /**
     * What the chat model asked for, in any case. Landscape when it left it out or named something else, so a slip
     * never fails the request.
     */
    public static MediaOrientation of(String name) {
        String normalized = StringUtils.trimToEmpty(name).toUpperCase(Locale.ROOT);

        for (MediaOrientation mediaOrientation : values()) {
            if (mediaOrientation.name().equals(normalized)) {
                return mediaOrientation;
            }
        }

        return LANDSCAPE;
    }

    public static MediaOrientation of(int width, int height) {
        if (width == height) {
            return SQUARE;
        }

        return width > height ? LANDSCAPE : PORTRAIT;
    }

    public String imageSize() {
        return imageSize;
    }

    public String videoSize() {
        return videoSize;
    }
}
