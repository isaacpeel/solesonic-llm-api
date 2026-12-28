package com.solesonic.service.image;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

class ImageProgressClientTest {

    @Test
    void isOffWithoutAProgressUri() {
        ImageProgressClient imageProgressClient = new ImageProgressClient(RestClient.builder(), "");

        assertThat(imageProgressClient.isEnabled()).isFalse();
        assertThat(imageProgressClient.read("isaac", "a lighthouse")).isEmpty();
    }

    @Test
    void readsNothingWhenTheImageServiceCannotBeReached() {
        ImageProgressClient imageProgressClient = new ImageProgressClient(RestClient.builder(), "http://127.0.0.1:1");

        assertThat(imageProgressClient.isEnabled()).isTrue();
        assertThat(imageProgressClient.read("isaac", "a lighthouse")).isEmpty();
    }

    @Test
    void hashesThePromptTheSameWayAsTheImageService() {
        assertThat(ImageProgressClient.sha256("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
}
