package com.solesonic.config.a2a;

import io.micrometer.tracing.CurrentTraceContext;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.a2aproject.sdk.client.transport.spi.interceptors.PayloadAndHeaders;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class A2ATracePropagationInterceptorTest {

    private static final String TRACEPARENT = "00-0f62dc07eedbceba0def93c375d32671-1111111111111111-01";

    @Test
    @SuppressWarnings("unchecked")
    void injectsTheCurrentTraceContextAndKeepsTheOtherHeaders() {
        TraceContext traceContext = mock(TraceContext.class);
        Tracer tracer = tracerWith(traceContext);
        Propagator propagator = mock(Propagator.class);
        doAnswer(invocation -> {
            Propagator.Setter<Map<String, String>> setter = invocation.getArgument(2);
            setter.set(invocation.getArgument(1), "traceparent", TRACEPARENT);
            return null;
        }).when(propagator).inject(eq(traceContext), any(), any());

        Map<String, String> headers = Map.of("x-litellm-api-key", "Bearer k");
        PayloadAndHeaders result = new A2ATracePropagationInterceptor(tracer, propagator)
                .intercept("message/stream", "payload", headers, null, null);

        assertThat(result.getHeaders()).containsEntry("traceparent", TRACEPARENT).containsEntry("x-litellm-api-key", "Bearer k");
        assertThat(result.getPayload()).isEqualTo("payload");
        assertThat(headers).doesNotContainKey("traceparent");
    }

    @Test
    void leavesTheHeadersAloneOutsideATrace() {
        Map<String, String> headers = Map.of("x-litellm-api-key", "Bearer k");
        PayloadAndHeaders result = new A2ATracePropagationInterceptor(tracerWith(null), Propagator.NOOP)
                .intercept("message/stream", "payload", headers, null, null);

        assertThat(result.getHeaders()).isEqualTo(headers);
    }

    private static Tracer tracerWith(TraceContext traceContext) {
        Tracer tracer = mock(Tracer.class);
        CurrentTraceContext currentTraceContext = mock(CurrentTraceContext.class);
        when(tracer.currentTraceContext()).thenReturn(currentTraceContext);
        when(currentTraceContext.context()).thenReturn(traceContext);
        return tracer;
    }
}
