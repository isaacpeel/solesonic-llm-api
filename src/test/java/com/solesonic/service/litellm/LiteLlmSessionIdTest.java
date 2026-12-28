package com.solesonic.service.litellm;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Scope;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LiteLlmSessionIdTest {

    @Test
    void isTheCurrentTraceId() {
        SpanContext spanContext = SpanContext.create("4bf92f3577b34da6a3ce929d0e0e4736", "00f067aa0ba902b7",
                TraceFlags.getSampled(), TraceState.getDefault());

        try (Scope ignored = Span.wrap(spanContext).makeCurrent()) {
            assertThat(LiteLlmSessionId.current()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
        }
    }

    @Test
    void isANewIdOutsideATrace() {
        String first = LiteLlmSessionId.current();

        assertThat(first).matches("[0-9a-f]{32}");
        assertThat(LiteLlmSessionId.current()).isNotEqualTo(first);
    }
}
