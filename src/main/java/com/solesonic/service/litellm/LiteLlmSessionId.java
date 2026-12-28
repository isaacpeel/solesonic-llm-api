package com.solesonic.service.litellm;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;

import java.util.UUID;

/**
 * The session LiteLLM files a call's spend under. LiteLLM groups calls into a session by the
 * {@code traceparent} trace id when nothing else is sent, so a chat turn is one session in its logs.
 * Work that outlives the turn, such as a video the poller follows for minutes, sends the turn's id
 * again explicitly with {@link #HEADER}, so its calls land in the session that asked for it.
 */
public final class LiteLlmSessionId {

    /**
     * LiteLLM's explicit session header; it outranks the trace id.
     */
    public static final String HEADER = "x-litellm-session-id";

    /**
     * The request field solesonic-video-generation reads the session from, so its own LiteLLM calls for
     * the video join it too. LiteLLM passes unknown fields of a video create through to the service.
     */
    public static final String VIDEO_REQUEST_FIELD = "solesonic_session_id";

    private LiteLlmSessionId() {
    }

    /**
     * The current trace id, which is the session LiteLLM gives this turn's other calls; a new id when
     * there is no trace.
     */
    public static String current() {
        SpanContext spanContext = Span.current().getSpanContext();

        return spanContext.isValid() ? spanContext.getTraceId() : UUID.randomUUID().toString().replace("-", "");
    }
}
