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
 * An OpenAI SDK client for speech, on the same endpoint chat uses. A client of its own because of its
 * short timeout, and without retries: a clip that comes late is no use to a listener.
 * <p>
 * The customizers put {@code UserLlmKeyInterceptor} on it, so a call that forgets the user's key is
 * refused rather than sent on the shared one.
 */
@Configuration
public class SpeechOpenAiConfig {
    public static final String SPEECH_OPENAI_CLIENT = "SPEECH_OPENAI_CLIENT";

    @Bean(defaultCandidate = false)
    @Qualifier(SPEECH_OPENAI_CLIENT)
    public OpenAIClient speechOpenAiClient(@Value("${spring.ai.openai.api-key}") String apiKey,
                                           @Value("${spring.ai.openai.base-url}") String baseUrl,
                                           @Value("${solesonic.llm.speech.read-timeout}") Duration readTimeout,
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
