package com.solesonic.service.model3d;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

/**
 * Draws a binary STL as a small PNG on a transparent background, from the angle the client's 3D viewer starts at.
 */
final class StlThumbnailRenderer {
    private static final int PIXELS = 400;
    private static final int SAMPLES = 2;
    private static final int SIDE = PIXELS * SAMPLES;
    private static final double MARGIN = 0.08;

    private static final int HEADER_BYTES = 84;
    private static final int COUNT_OFFSET = 80;
    private static final int TRIANGLE_BYTES = 50;
    private static final int NORMAL_BYTES = 12;
    private static final int VERTEX_BYTES = 12;

    private static final double[] TOWARD_CAMERA = unit(0.7, -1, 0.6);
    private static final double[] RIGHT = unit(-TOWARD_CAMERA[1], TOWARD_CAMERA[0], 0);
    private static final double[] UP = cross(TOWARD_CAMERA, RIGHT);
    private static final double[] LIGHT = unit(-1, 1.5, 1.6);
    private static final double AMBIENT = 0.38;
    private static final int[] COLOR = {0x9d, 0xb7, 0xd9};

    private final ByteBuffer stl;
    private final int triangles;
    private final double[] corners = new double[9];
    private final float[] depth = new float[SIDE * SIDE];
    private final float[] shade = new float[SIDE * SIDE];

    private StlThumbnailRenderer(ByteBuffer stl, int triangles) {
        this.stl = stl;
        this.triangles = triangles;
    }

    static void render(Path stlFile, Path png) throws IOException {
        BufferedImage image = draw(stlFile);
        Path temporary = Files.createTempFile(png.getParent(), ".thumbnail", ".png");

        try {
            if (!ImageIO.write(image, "png", temporary.toFile())) {
                throw new IOException("No PNG writer");
            }

            Files.move(temporary, png, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static BufferedImage draw(Path stlFile) throws IOException {
        try (FileChannel channel = FileChannel.open(stlFile, StandardOpenOption.READ)) {
            long size = channel.size();

            if (size < HEADER_BYTES + TRIANGLE_BYTES) {
                throw new IOException("Not a binary STL: " + stlFile.getFileName());
            }

            ByteBuffer stl = channel.map(FileChannel.MapMode.READ_ONLY, 0, size).order(ByteOrder.LITTLE_ENDIAN);
            int triangles = stl.getInt(COUNT_OFFSET);

            if (triangles <= 0 || HEADER_BYTES + (long) triangles * TRIANGLE_BYTES > size) {
                throw new IOException("Not a binary STL: " + stlFile.getFileName());
            }

            return new StlThumbnailRenderer(stl, triangles).draw();
        }
    }

    private BufferedImage draw() {
        double left = Double.POSITIVE_INFINITY;
        double right = Double.NEGATIVE_INFINITY;
        double bottom = Double.POSITIVE_INFINITY;
        double top = Double.NEGATIVE_INFINITY;

        for (int triangle = 0; triangle < triangles; triangle++) {
            readCorners(triangle);

            for (int corner = 0; corner < 9; corner += 3) {
                left = Math.min(left, corners[corner]);
                right = Math.max(right, corners[corner]);
                bottom = Math.min(bottom, corners[corner + 1]);
                top = Math.max(top, corners[corner + 1]);
            }
        }

        double scale = SIDE * (1 - 2 * MARGIN) / Math.max(right - left, top - bottom);
        double centerX = (left + right) / 2;
        double centerY = (bottom + top) / 2;

        Arrays.fill(depth, Float.NEGATIVE_INFINITY);

        for (int triangle = 0; triangle < triangles; triangle++) {
            readCorners(triangle);

            for (int corner = 0; corner < 9; corner += 3) {
                corners[corner] = (corners[corner] - centerX) * scale + SIDE / 2.0;
                corners[corner + 1] = (corners[corner + 1] - centerY) * scale + SIDE / 2.0;
                corners[corner + 2] *= scale;
            }

            fillTriangle();
        }

        return downsample();
    }

    /**
     * One triangle's corners as the camera sees them: x to the right, y up, z towards the camera.
     */
    private void readCorners(int triangle) {
        int start = HEADER_BYTES + triangle * TRIANGLE_BYTES + NORMAL_BYTES;

        for (int corner = 0; corner < 3; corner++) {
            int offset = start + corner * VERTEX_BYTES;
            double x = stl.getFloat(offset);
            double y = stl.getFloat(offset + 4);
            double z = stl.getFloat(offset + 8);

            corners[corner * 3] = x * RIGHT[0] + y * RIGHT[1] + z * RIGHT[2];
            corners[corner * 3 + 1] = x * UP[0] + y * UP[1] + z * UP[2];
            corners[corner * 3 + 2] = x * TOWARD_CAMERA[0] + y * TOWARD_CAMERA[1] + z * TOWARD_CAMERA[2];
        }
    }

    private void fillTriangle() {
        double ax = corners[0];
        double ay = corners[1];
        double az = corners[2];
        double[] ab = {corners[3] - ax, corners[4] - ay, corners[5] - az};
        double[] ac = {corners[6] - ax, corners[7] - ay, corners[8] - az};
        double[] normal = cross(ab, ac);
        double area = normal[2];

        //Turned away from the camera, or edge on to it.
        if (!(area > 1e-9)) {
            return;
        }

        double length = Math.sqrt(dot(normal, normal));
        float brightness = (float) (AMBIENT + (1 - AMBIENT) * Math.max(0, dot(normal, LIGHT) / length));

        int firstColumn = (int) Math.max(0, Math.floor(Math.min(ax, Math.min(corners[3], corners[6]))));
        int lastColumn = (int) Math.min(SIDE - 1, Math.ceil(Math.max(ax, Math.max(corners[3], corners[6]))));
        int firstRow = (int) Math.max(0, Math.floor(Math.min(ay, Math.min(corners[4], corners[7]))));
        int lastRow = (int) Math.min(SIDE - 1, Math.ceil(Math.max(ay, Math.max(corners[4], corners[7]))));

        for (int row = firstRow; row <= lastRow; row++) {
            for (int column = firstColumn; column <= lastColumn; column++) {
                double x = column + 0.5 - ax;
                double y = row + 0.5 - ay;
                double alongAb = (x * ac[1] - ac[0] * y) / area;
                double alongAc = (ab[0] * y - x * ab[1]) / area;

                if (alongAb < -1e-6 || alongAc < -1e-6 || alongAb + alongAc > 1 + 1e-6) {
                    continue;
                }

                float z = (float) (az + alongAb * ab[2] + alongAc * ac[2]);
                int pixel = row * SIDE + column;

                if (z > depth[pixel]) {
                    depth[pixel] = z;
                    shade[pixel] = brightness;
                }
            }
        }
    }

    private BufferedImage downsample() {
        BufferedImage image = new BufferedImage(PIXELS, PIXELS, BufferedImage.TYPE_INT_ARGB);

        for (int row = 0; row < PIXELS; row++) {
            for (int column = 0; column < PIXELS; column++) {
                int covered = 0;
                double brightness = 0;

                for (int sample = 0; sample < SAMPLES * SAMPLES; sample++) {
                    int pixel = (row * SAMPLES + sample / SAMPLES) * SIDE + column * SAMPLES + sample % SAMPLES;

                    if (depth[pixel] != Float.NEGATIVE_INFINITY) {
                        covered++;
                        brightness += shade[pixel];
                    }
                }

                if (covered > 0) {
                    image.setRGB(column, PIXELS - 1 - row, argb(255 * covered / (SAMPLES * SAMPLES), brightness / covered));
                }
            }
        }

        return image;
    }

    private static int argb(int alpha, double brightness) {
        return alpha << 24
                | (int) (COLOR[0] * brightness) << 16
                | (int) (COLOR[1] * brightness) << 8
                | (int) (COLOR[2] * brightness);
    }

    private static double[] unit(double x, double y, double z) {
        double length = Math.sqrt(x * x + y * y + z * z);

        return new double[]{x / length, y / length, z / length};
    }

    private static double[] cross(double[] first, double[] second) {
        return new double[]{
                first[1] * second[2] - first[2] * second[1],
                first[2] * second[0] - first[0] * second[2],
                first[0] * second[1] - first[1] * second[0]};
    }

    private static double dot(double[] first, double[] second) {
        return first[0] * second[0] + first[1] * second[1] + first[2] * second[2];
    }
}
