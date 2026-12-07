package com.solesonic.config.openai;

import com.openai.client.OpenAIClient;
import com.openai.client.OpenAIClientImpl;
import com.openai.core.ClientOptions;
import org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer;
import org.springframework.ai.openai.http.okhttp.SpringAiOpenAiHttpClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.List;

/**
 * An OpenAI SDK client for video generation, on the same endpoint chat uses. A client of its own for
 * its timeout: creating a job and reading its status answer in seconds, and only the download of a
 * finished clip takes longer. It never retries a create, because a retry is a second render.
 * <p>
 * The customizers put {@code UserLlmKeyInterceptor} on it, so a call that forgets the user's key is
 * refused rather than sent on the shared one.
 */
@Configuration
public class VideoOpenAiConfig {
    public static final String VIDEO_OPENAI_CLIENT = "VIDEO_OPENAI_CLIENT";

    @Bean(defaultCandidate = false)
    @Qualifier(VIDEO_OPENAI_CLIENT)
    public OpenAIClient videoOpenAiClient(@Value("${spring.ai.openai.api-key}") String apiKey,
                                          @Value("${spring.ai.openai.base-url}") String baseUrl,
                                          @Value("${solesonic.llm.video.read-timeout}") Duration readTimeout,
                                          List<OpenAiHttpClientBuilderCustomizer> httpClientBuilderCustomizers) {
        SpringAiOpenAiHttpClient.Builder httpClientBuilder = SpringAiOpenAiHttpClient.builder().timeout(readTimeout);

        httpClientBuilderCustomizers.forEach(customizer -> customizer.customize(httpClientBuilder));

        ClientOptions clientOptions = ClientOptions.builder()
                .httpClient(httpClientBuilder.build())
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .timeout(readTimeout)
                .maxRetries(0)
                .build();

        return new OpenAIClientImpl(clientOptions);
    }
}
