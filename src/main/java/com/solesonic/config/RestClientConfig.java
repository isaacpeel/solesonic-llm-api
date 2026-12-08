package com.solesonic.config;

import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import java.time.Duration;

@Configuration
public class RestClientConfig {

    /**
     * Replaces Boot's own builder, so Boot's observation customizer never reaches it: the registry is set here,
     * or no RestClient built from this would carry {@code traceparent} (the video service, LiteLLM model info).
     */
    @Bean
    public RestClient.Builder restClientBuilder(@Value("${solesonic.llm.uri.ingestion.read-timeout:30s}") Duration readTimeout,
                                                ObjectProvider<ObservationRegistry> observationRegistry) {

        HttpClientSettings httpClientSettings = HttpClientSettings.defaults()
                .withReadTimeout(readTimeout);

        return RestClient.builder()
                .requestFactory(ClientHttpRequestFactoryBuilder.detect().build(httpClientSettings))
                .observationRegistry(observationRegistry.getIfAvailable(() -> ObservationRegistry.NOOP));
    }
}
