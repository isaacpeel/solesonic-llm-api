package com.solesonic.model.image;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MediaOrientationTest {

    @Test
    void readsWhatTheModelNamedInAnyCase() {
        assertThat(MediaOrientation.of("portrait")).isEqualTo(MediaOrientation.PORTRAIT);
        assertThat(MediaOrientation.of(" SQUARE ")).isEqualTo(MediaOrientation.SQUARE);
    }

    @Test
    void isLandscapeWhenTheModelNamedNothingUsable() {
        assertThat(MediaOrientation.of(null)).isEqualTo(MediaOrientation.LANDSCAPE);
        assertThat(MediaOrientation.of("16:9")).isEqualTo(MediaOrientation.LANDSCAPE);
    }

    @Test
    void takesTheShapeOfAPicture() {
        assertThat(MediaOrientation.of(1920, 1080)).isEqualTo(MediaOrientation.LANDSCAPE);
        assertThat(MediaOrientation.of(1080, 1920)).isEqualTo(MediaOrientation.PORTRAIT);
        assertThat(MediaOrientation.of(512, 512)).isEqualTo(MediaOrientation.SQUARE);
    }
}
