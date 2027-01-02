package com.solesonic.tools;

import com.solesonic.model.chat.ModelCallMetadata;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.model.ToolContext;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.util.List;

/**
 * One turn's way for a tool to write the reply itself: what it {@link #add}s reaches the chat at once, and once it has
 * {@link #finish}ed, its text is the turn's reply and the model isn't asked to write another.
 * <p>
 * Carried in the tool context under {@link #LIVE_ANSWER}; {@link LiveAnswerToolCallingManager} opens it only for a tool
 * the model called alone, because with other results to report the model has to write the reply. A tool that finds none
 * open returns its result to the model as usual.
 */
public final class LiveAnswer {
    public static final String LIVE_ANSWER = "liveAnswer";

    private static final String SEPARATOR = "\n\n";

    private final Sinks.Many<String> sink = Sinks.many().unicast().onBackpressureBuffer();
    private final StringBuilder shown = new StringBuilder();
    private boolean open;
    private boolean finished;
    private boolean textBefore;
    private @Nullable List<ModelCallMetadata> modelCalls = List.of();

    /**
     * The open answer of the turn this tool call belongs to, or null when the model is to write the reply.
     */
    public static @Nullable LiveAnswer openIn(ToolContext toolContext) {
        return toolContext.getContext().get(LIVE_ANSWER) instanceof LiveAnswer liveAnswer && liveAnswer.isOpen()
                ? liveAnswer : null;
    }

    synchronized void open() {
        open = true;
    }

    /**
     * Late text from a call that was given up on is dropped from here on.
     */
    synchronized void close() {
        open = false;
    }

    private synchronized boolean isOpen() {
        return open;
    }

    /**
     * The model wrote something before calling the tool, so the answer starts a new paragraph.
     */
    public synchronized void textBefore() {
        textBefore = true;
    }

    public synchronized void add(String text) {
        if (!open || finished || text.isEmpty()) {
            return;
        }

        String shownText = shown.isEmpty() && textBefore ? SEPARATOR + text : text;
        shown.append(shownText);
        sink.tryEmitNext(shownText);
    }

    public synchronized boolean started() {
        return !shown.isEmpty();
    }

    /**
     * @param modelCalls the model calls of whoever wrote it, empty when they aren't known, null when it was the chat model
     */
    public synchronized void finish(@Nullable List<ModelCallMetadata> modelCalls) {
        this.modelCalls = modelCalls;
        finished = true;
    }

    /**
     * The model calls behind the finished reply, or null while the chat model is the one writing it.
     */
    public synchronized @Nullable List<ModelCallMetadata> modelCalls() {
        return finished ? modelCalls : null;
    }

    /**
     * Whether the reply is written, so nothing the chat model's stream still carries is to be shown.
     */
    public synchronized boolean finished() {
        return finished;
    }

    /**
     * Everything shown, as the turn's reply is saved.
     */
    synchronized String text() {
        return shown.toString();
    }

    /**
     * {@code modelText} with this answer's text in it as it is written. Ends when {@code modelText} does.
     */
    public Flux<String> mergedInto(Flux<String> modelText) {
        Flux<String> model = modelText
                .filter(_ -> !finished())
                .doOnNext(_ -> textBefore())
                .doOnTerminate(sink::tryEmitComplete);

        return Flux.merge(sink.asFlux(), model);
    }
}
