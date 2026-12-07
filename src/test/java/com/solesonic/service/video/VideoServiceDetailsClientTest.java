package com.solesonic.service.video;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

class VideoServiceDetailsClientTest {

    @Test
    void findsTheServicesIdInsideLiteLlmsId() {
        String wrapped = "video_" + Base64.getEncoder().encodeToString(
                "litellm:custom_llm_provider:openai;model_id:solesonic-video;video_id:video_c92771e764d44dee9fb6a2780a638099;deployment_id:x"
                        .getBytes(StandardCharsets.UTF_8));

        assertThat(VideoServiceDetailsClient.serviceId(wrapped)).contains("video_c92771e764d44dee9fb6a2780a638099");
    }

    @Test
    void ignoresIdsInAnyOtherShape() {
        assertThat(VideoServiceDetailsClient.serviceId(null)).isEmpty();
        assertThat(VideoServiceDetailsClient.serviceId("video_not-base64!")).isEmpty();
        assertThat(VideoServiceDetailsClient.serviceId("video_" + Base64.getEncoder().encodeToString("nothing here".getBytes(StandardCharsets.UTF_8)))).isEmpty();
        assertThat(VideoServiceDetailsClient.serviceId("abc")).isEmpty();
    }
}
