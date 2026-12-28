package com.solesonic.service.model3d;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StlThumbnailRendererTest {

    private static final float[][] UPWARD_SQUARE = {
            {0, 0, 0, 10, 0, 0, 10, 10, 0},
            {0, 0, 0, 10, 10, 0, 0, 10, 0}};

    @TempDir
    private Path tempDir;

    @Test
    void drawsTheModelInTheMiddleOfATransparentPicture() throws IOException {
        Path png = tempDir.resolve("model.png");

        StlThumbnailRenderer.render(stl(UPWARD_SQUARE), png);

        BufferedImage image = ImageIO.read(png.toFile());
        assertThat(image.getWidth()).isEqualTo(400);
        assertThat(image.getHeight()).isEqualTo(400);
        assertThat(image.getRGB(200, 200) >>> 24).isEqualTo(255);
        assertThat(image.getRGB(2, 2) >>> 24).isZero();
        try (var files = Files.list(tempDir)) {
            assertThat(files).hasSize(2);
        }
    }

    @Test
    void refusesAFileThatIsNotAWholeBinaryStl() throws IOException {
        Path text = Files.writeString(tempDir.resolve("text.stl"), "solid");
        Path cut = tempDir.resolve("cut.stl");
        Files.write(cut, Arrays.copyOf(Files.readAllBytes(stl(UPWARD_SQUARE)), 140));
        Path png = tempDir.resolve("model.png");

        assertThatThrownBy(() -> StlThumbnailRenderer.render(text, png)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> StlThumbnailRenderer.render(cut, png)).isInstanceOf(IOException.class);
        assertThat(png).doesNotExist();
    }

    private Path stl(float[][] triangles) throws IOException {
        ByteBuffer bytes = ByteBuffer.allocate(84 + 50 * triangles.length).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(80, triangles.length);

        for (int triangle = 0; triangle < triangles.length; triangle++) {
            for (int value = 0; value < 9; value++) {
                bytes.putFloat(84 + 50 * triangle + 12 + 4 * value, triangles[triangle][value]);
            }
        }

        return Files.write(tempDir.resolve("model.stl"), bytes.array());
    }
}
