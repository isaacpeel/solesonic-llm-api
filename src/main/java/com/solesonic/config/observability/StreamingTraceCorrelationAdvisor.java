package com.solesonic.config.observability;

import org.jspecify.annotations.NonNull;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.core.Ordered;
import reactor.core.publisher.Flux;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Gives every streamed model call a fresh id in {@link StreamingTraceCorrelation#HEADER}, which ties the call's
 * HTTP request to its chat observation (see {@link StreamingTraceCorrelation}). Beneath {@code ToolCallingAdvisor},
 * like the other per-round advisors, so each round trip gets its own id.
 */
public class StreamingTraceCorrelationAdvisor implements StreamAdvisor {

    static final int ORDER = Ordered.LOWEST_PRECEDENCE - 3;

    @Override
    public @NonNull Flux<ChatClientResponse> adviseStream(@NonNull ChatClientRequest chatClientRequest,
                                                          StreamAdvisorChain streamAdvisorChain) {
        return streamAdvisorChain.nextStream(tagged(chatClientRequest));
    }

    static ChatClientRequest tagged(ChatClientRequest chatClientRequest) {
        Prompt prompt = chatClientRequest.prompt();
        if (!(prompt.getOptions() instanceof OpenAiChatOptions options)) {
            return chatClientRequest;
        }

        Map<String, String> headers = new HashMap<>();
        if (options.getCustomHeaders() != null) {
            headers.putAll(options.getCustomHeaders());
        }
        headers.put(StreamingTraceCorrelation.HEADER, UUID.randomUUID().toString());

        OpenAiChatOptions taggedOptions = options.mutate().customHeaders(headers).build();
        return chatClientRequest.mutate()
                .prompt(prompt.mutate().chatOptions(taggedOptions).build())
                .build();
    }

    @Override
    public @NonNull String getName() {
        return StreamingTraceCorrelationAdvisor.class.getSimpleName();
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
