package com.solesonic.config.a2a;

import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.a2aproject.sdk.client.transport.spi.interceptors.ClientCallContext;
import org.a2aproject.sdk.client.transport.spi.interceptors.ClientCallInterceptor;
import org.a2aproject.sdk.client.transport.spi.interceptors.PayloadAndHeaders;
import org.a2aproject.sdk.spec.AgentCard;
import org.jspecify.annotations.NonNull;

import java.util.HashMap;
import java.util.Map;

/**
 * Puts the current trace context ({@code traceparent}) on A2A calls. The A2A SDK sends them on its own HTTP
 * client, which Micrometer does not instrument, so without this LiteLLM's agent gateway and the agent behind it
 * start a trace of their own instead of joining the chat's.
 */
public class A2ATracePropagationInterceptor extends ClientCallInterceptor {

    private final Tracer tracer;
    private final Propagator propagator;

    public A2ATracePropagationInterceptor(Tracer tracer, Propagator propagator) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    @Override
    @NonNull
    public PayloadAndHeaders intercept(@NonNull String methodName,
                                       Object payload,
                                       @NonNull Map<String, String> headers,
                                       AgentCard agentCard,
                                       ClientCallContext clientCallContext) {
        TraceContext traceContext = tracer.currentTraceContext().context();

        if (traceContext == null) {
            return new PayloadAndHeaders(payload, headers);
        }

        Map<String, String> tracedHeaders = new HashMap<>(headers);
        propagator.inject(traceContext, tracedHeaders, Map::put);

        return new PayloadAndHeaders(payload, tracedHeaders);
    }
}
