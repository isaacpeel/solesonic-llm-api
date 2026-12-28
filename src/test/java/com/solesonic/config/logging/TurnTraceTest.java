package com.solesonic.config.logging;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.contextpropagation.ObservationThreadLocalAccessor;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.handler.TracingObservationHandler;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.util.context.Context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TurnTraceTest {

    private static final String TRACE_ID = "0f62dc07eedbceba0def93c375d32671";

    @Test
    void theCallersObservationIsCapturedAndReachesADetachedRun() {
        ObservationRegistry registry = registry();
        Observation request = Observation.start("http.server.requests", registry);
        Observation captured;
        try (Observation.Scope _ = request.openScope()) {
            captured = TurnTrace.capture();
        }
        assertThat(captured).isSameAs(request);
        assertThat(TurnTrace.capture()).isNull();

        Observation seen = Mono.deferContextual(context -> Mono.justOrEmpty(
                        context.<Observation>getOrEmpty(ObservationThreadLocalAccessor.KEY)))
                .contextWrite(TurnTrace.into(captured))
                .block();
        assertThat(seen).isSameAs(request);
        request.stop();
    }

    @Test
    void aMoreSpecificParentDownstreamWins() {
        ObservationRegistry registry = registry();
        Observation outer = Observation.start("outer", registry);
        Observation inner = Observation.start("inner", registry);

        Context context = TurnTrace.into(outer).apply(Context.of(ObservationThreadLocalAccessor.KEY, inner));
        assertThat(context.<Observation>get(ObservationThreadLocalAccessor.KEY)).isSameAs(inner);
        assertThat(TurnTrace.parent(Context.empty(), outer)).isSameAs(outer);
        assertThat(TurnTrace.into(null).apply(Context.empty()).isEmpty()).isTrue();
    }

    @Test
    void theTraceIdOfASampledSpanIsRead() {
        assertThat(TurnTrace.traceId(observationWith(TRACE_ID, true))).isEqualTo(TRACE_ID);
    }

    @Test
    void anUnsampledSpanHasNoTraceId() {
        assertThat(TurnTrace.traceId(observationWith(TRACE_ID, false))).isNull();
    }

    @Test
    void anEmptyOrAllZeroTraceIdIsNone() {
        assertThat(TurnTrace.traceId(observationWith("", true))).isNull();
        assertThat(TurnTrace.traceId(observationWith("0".repeat(32), true))).isNull();
    }

    @Test
    void withoutAnObservationOrASpanThereIsNoTraceId() {
        assertThat(TurnTrace.traceId(null)).isNull();
        assertThat(TurnTrace.traceId(Observation.NOOP)).isNull();
        assertThat(TurnTrace.traceId(Observation.start("untraced", registry()))).isNull();

        Observation withoutSpan = Observation.start("without-span", registry());
        withoutSpan.getContext().put(TracingObservationHandler.TracingContext.class, new TracingObservationHandler.TracingContext());
        assertThat(TurnTrace.traceId(withoutSpan)).isNull();
    }

    private static Observation observationWith(String traceId, boolean sampled) {
        TraceContext traceContext = mock(TraceContext.class);
        when(traceContext.traceId()).thenReturn(traceId);
        when(traceContext.sampled()).thenReturn(sampled);
        Span span = mock(Span.class);
        when(span.context()).thenReturn(traceContext);

        TracingObservationHandler.TracingContext tracingContext = new TracingObservationHandler.TracingContext();
        tracingContext.setSpan(span);
        Observation observation = Observation.start("http.server.requests", registry());
        observation.getContext().put(TracingObservationHandler.TracingContext.class, tracingContext);

        return observation;
    }

    private static ObservationRegistry registry() {
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(context -> true);
        return registry;
    }
}
