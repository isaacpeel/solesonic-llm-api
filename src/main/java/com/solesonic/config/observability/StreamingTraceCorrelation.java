package com.solesonic.config.observability;

import io.micrometer.core.instrument.binder.okhttp3.OkHttpContext;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationPredicate;
import okhttp3.Request;
import org.springframework.ai.chat.observation.ChatModelObservationContext;
import org.springframework.ai.openai.OpenAiChatOptions;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Puts a streamed model call's HTTP request under the chat observation that made it.
 * <p>
 * The OpenAI SDK's async client hands every streaming request to {@code ForkJoinPool.commonPool()}
 * ({@code thenComposeAsync} without an executor) before the HTTP client sees it, so no observation is current
 * when OkHttp's observation starts: it became a root span, LiteLLM continued that new trace, and the chat's
 * trace never showed the call. {@link StreamingTraceCorrelationAdvisor} tags each model call's options with an
 * id in {@link #HEADER}. When the chat observation for that call is created this remembers it under the id;
 * when the OkHttp observation carrying the header is created, before any handler starts its span, this makes
 * the chat observation its parent and takes the header off the request.
 * <p>
 * An {@link ObservationPredicate} because predicates run after the parent is taken from the current
 * observation and before the handlers start the span, whatever order the handlers are registered in. It never
 * vetoes an observation.
 */
public class StreamingTraceCorrelation implements ObservationPredicate {

    public static final String HEADER = "x-solesonic-observation";

    private static final long TTL_NANOS = Duration.ofMinutes(10).toNanos();

    private final Map<String, Pending> chats = new ConcurrentHashMap<>();

    private record Pending(Observation.ContextView chat, long createdAt) {
    }

    @Override
    public boolean test(String name, Observation.Context context) {
        if (context instanceof ChatModelObservationContext chat) {
            remember(chat);
        } else if (context instanceof OkHttpContext http) {
            adopt(http);
        }
        return true;
    }

    private void remember(ChatModelObservationContext chat) {
        if (!(chat.getRequest().getOptions() instanceof OpenAiChatOptions options) || options.getCustomHeaders() == null) {
            return;
        }
        String id = options.getCustomHeaders().get(HEADER);
        if (id == null) {
            return;
        }
        long now = System.nanoTime();
        chats.values().removeIf(pending -> now - pending.createdAt() > TTL_NANOS);
        chats.put(id, new Pending(chat, now));
    }

    private void adopt(OkHttpContext http) {
        Request.Builder carrier = http.getCarrier();
        if (carrier == null) {
            return;
        }
        String id = carrier.build().header(HEADER);
        if (id == null) {
            return;
        }
        carrier.removeHeader(HEADER);
        Pending pending = chats.remove(id);
        if (pending != null && http.getParentObservation() == null) {
            http.setParentObservation(pending::chat);
        }
    }

    int pendingCount() {
        return chats.size();
    }
}
