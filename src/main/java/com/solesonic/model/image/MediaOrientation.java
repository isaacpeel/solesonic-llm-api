package com.solesonic.model.image;

import org.apache.commons.lang3.StringUtils;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.Optional;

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
        return requested(name).orElse(LANDSCAPE);
    }

    /**
     * What the chat model asked for, or empty when it left it out or named something else.
     */
    public static Optional<MediaOrientation> requested(String name) {
        String normalized = StringUtils.trimToEmpty(name).toUpperCase(Locale.ROOT);

        for (MediaOrientation mediaOrientation : values()) {
            if (mediaOrientation.name().equals(normalized)) {
                return Optional.of(mediaOrientation);
            }
        }

        return Optional.empty();
    }

    /**
     * An image's shape, or empty when it cannot be read: Java reads PNG and JPEG, not WebP.
     */
    public static Optional<MediaOrientation> ofImage(byte[] imageData) {
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(imageData));

            return image == null ? Optional.empty() : Optional.of(of(image.getWidth(), image.getHeight()));
        } catch (IOException _) {
            return Optional.empty();
        }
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
