package com.solesonic.config.a2a;

import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.WebClient;

@Configuration
public class LiteLlmA2AWebClientConfig {

    public static final String LITELLM_A2A_WEB_CLIENT = "liteLlmA2AWebClient";
    public static final String LITELLM_API_KEY_HEADER = "x-litellm-api-key";

    /**
     * Carries the virtual key in LiteLLM's own header and has no OAuth filter, so nothing on it can put
     * a token in {@code Authorization}.
     */
    @Bean(defaultCandidate = false)
    @Qualifier(LITELLM_A2A_WEB_CLIENT)
    public WebClient liteLlmA2AWebClient(A2AClientProperties a2AClientProperties) {
        A2AClientProperties.Litellm litellm = a2AClientProperties.litellm();

        return WebClient.builder()
                .baseUrl(litellm.baseUri())
                .defaultHeader(LITELLM_API_KEY_HEADER, bearer(litellm.apiKey()))
                .build();
    }

    @Bean
    public A2ATracePropagationInterceptor a2aTracePropagationInterceptor(ObjectProvider<Tracer> tracer,
                                                                         ObjectProvider<Propagator> propagator) {
        return new A2ATracePropagationInterceptor(tracer.getIfAvailable(() -> Tracer.NOOP),
                propagator.getIfAvailable(() -> Propagator.NOOP));
    }

    static String bearer(String apiKey) {
        return "Bearer " + apiKey;
    }
}
