package com.solesonic.model.a2a;

import com.solesonic.model.chat.ModelCallMetadata;
import com.solesonic.model.chat.ResponseMetadata;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The model calls a delegated agent made for its reply, which it sends on the task's final status as
 * {@code solesonic/responseMetadata}: {@code {"calls": [...]}}, each call in the shape of
 * {@link ModelCallMetadata}. The agents make their calls through LiteLLM, so each carries the same
 * {@code usage.tokens_per_second} and {@code x-litellm-model-name} a chat model call of this
 * application does, and the reply is saved with the same accounting.
 */
public final class A2AResponseMetadataExtension {
    private static final Logger log = LoggerFactory.getLogger(A2AResponseMetadataExtension.class);

    public static final String METADATA_KEY = "solesonic/responseMetadata";
    static final int MAX_CALLS = 32;

    private A2AResponseMetadataExtension() {
    }

    record ReportedCalls(@Nullable List<ModelCallMetadata> calls) {
    }

    /**
     * The calls in a final status's (or a finished task's) metadata; empty when it carries none or
     * they cannot be read, which leaves the reply saved without accounting, as before agents sent it.
     */
    public static List<ModelCallMetadata> calls(@Nullable Map<String, Object> metadata, JsonMapper jsonMapper) {
        if (metadata == null || !(metadata.get(METADATA_KEY) instanceof Map<?, ?> reported)) {
            return List.of();
        }

        try {
            List<ModelCallMetadata> calls = jsonMapper.convertValue(reported, ReportedCalls.class).calls();

            if (calls == null) {
                return List.of();
            }

            List<ModelCallMetadata> present = calls.stream().filter(Objects::nonNull).toList();

            return present.size() > MAX_CALLS ? present.subList(present.size() - MAX_CALLS, present.size()) : present;
        } catch (JacksonException | IllegalArgumentException exception) {
            log.warn("Ignoring unreadable A2A response metadata: {}", exception.getMessage());
            return List.of();
        }
    }

    /**
     * The reply's totals, named by its last call's requested model like a chat turn's; null when the
     * agent reported no calls.
     */
    public static @Nullable ResponseMetadata responseMetadata(List<ModelCallMetadata> calls) {
        if (calls.isEmpty()) {
            return null;
        }

        ModelCallMetadata last = calls.getLast();

        return ResponseMetadata.of(last.model(), null, null, last.finishReason(), calls);
    }
}
