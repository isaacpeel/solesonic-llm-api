package com.solesonic.config.logging;

import io.micrometer.observation.Observation;
import io.micrometer.observation.contextpropagation.ObservationThreadLocalAccessor;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.handler.TracingObservationHandler;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import reactor.util.context.Context;

import java.util.function.Function;

/**
 * Keeps a chat turn in the trace of the request that started it.
 * <p>
 * A turn runs detached ({@code subscribe()} on its own), so neither the caller's thread locals nor its Reactor context
 * reach it. {@link TurnMdc} carries the log ids across; this carries the current {@link Observation}, under the key
 * Spring AI's chat client and Reactor's automatic context propagation read their parent from. Without it the model
 * call, the tool calls and LiteLLM each start a trace of their own.
 */
public final class TurnTrace {

    private TurnTrace() {
    }

    /**
     * The observation current on the calling thread (the request's), or null outside one.
     */
    public static @Nullable Observation capture() {
        return ObservationThreadLocalAccessor.getInstance().getValue();
    }

    /**
     * For {@code contextWrite}: makes {@code parent} the current observation for everything upstream, unless a
     * subscriber further down already put a more specific one there.
     */
    public static Function<Context, Context> into(@Nullable Observation parent) {
        return context -> parent == null || context.hasKey(ObservationThreadLocalAccessor.KEY)
                ? context
                : context.put(ObservationThreadLocalAccessor.KEY, parent);
    }

    /**
     * The parent a detached run should use: what the subscriber's context carries, else what the caller had.
     */
    public static @Nullable Observation parent(reactor.util.context.ContextView context, @Nullable Observation caller) {
        return context.getOrDefault(ObservationThreadLocalAccessor.KEY, caller);
    }

    /**
     * The id of the trace {@code observation} belongs to, or null when it has none that can be looked up: no
     * observation, no span, no valid id, or a trace that was not sampled and so is never exported.
     */
    public static @Nullable String traceId(@Nullable Observation observation) {
        if (observation == null) {
            return null;
        }

        TracingObservationHandler.TracingContext tracingContext =
                observation.getContextView().get(TracingObservationHandler.TracingContext.class);
        Span span = tracingContext == null ? null : tracingContext.getSpan();

        if (span == null) {
            return null;
        }

        TraceContext traceContext = span.context();
        String traceId = traceContext.traceId();

        if (Boolean.FALSE.equals(traceContext.sampled()) || StringUtils.isBlank(traceId) || StringUtils.containsOnly(traceId, '0')) {
            return null;
        }

        return traceId;
    }
}
