package com.solesonic.service.decision;

import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.service.llm.LlmCredentialScope;
import org.springaicommunity.typesafe.RetryPolicy;
import org.springaicommunity.typesafe.TypeSafeClient;
import org.springaicommunity.typesafe.api.TypeSafeApi;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * The decision-model client: TypeSafe's System One API, served by LiteLLM at {@code <base-url>/systemone}.
 * <p>
 * Every call carries the key of the user whose turn it is, read from {@link LlmCredentialScope} when the request
 * is sent, like the other model calls a turn makes. Outside a user's scope it sends no key and LiteLLM refuses
 * it, which callers treat as no answer. One attempt, no retries: a decision is worth its tens of milliseconds
 * only if it doesn't hold up the turn.
 */
@Configuration
public class DecisionModelConfig {

    /**
     * LiteLLM serves it under the same /v1 as the chat models, which the base URL already ends in.
     */
    private static final String SYSTEM_ONE_PATH = "/systemone";

    @Bean
    public TypeSafeClient decisionClient(@Value("${solesonic.decision.base-url}") String baseUrl,
                                         @Value("${solesonic.decision.model}") String model,
                                         @Value("${solesonic.decision.timeout}") Duration timeout) {
        TypeSafeApi typeSafeApi = TypeSafeApi.builder()
                .baseUrl(baseUrl)
                .systemOnePath(SYSTEM_ONE_PATH)
                .apiKey(() -> LlmCredentialScope.userKey().map(LlmApiKey::value).orElse(""))
                .build();

        return TypeSafeClient.builder()
                .typeSafeApi(typeSafeApi)
                .defaultModel(model.isBlank() ? "kev-serv" : model)
                .timeout(timeout)
                .retryPolicy(RetryPolicy.noRetry())
                .build();
    }
}
