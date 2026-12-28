package com.solesonic.tools;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

/**
 * Ends every result of the web tool it wraps with a note that web content is undated unless it says otherwise, so the
 * chat model doesn't date it with today's date.
 * <p>
 * Asked for the NBA standings, the chat model extracted a standings page captured before the previous night's games and
 * presented it "as of this morning (December 14, 2026)", taking the date from the system prompt (2026-12-14). With
 * the same rule in the system prompt, Qwen4 still dated an undated page with today's date in 3 of 4 runs; with this
 * note at the end of the result, in none of 4, and a page that gave its date was dated with that date.
 */
public class UndatedWebResultToolCallback implements ToolCallback {

    static final String NOTE = System.lineSeparator() + System.lineSeparator()
            + "This result is web content. Unless the content itself gives a date or time, it doesn't say when it was "
            + "updated: don't date it with today's date, and don't call it current, live, up to date or as of today "
            + "or this morning. Say the source didn't give a date.";

    private final ToolCallback delegate;

    public UndatedWebResultToolCallback(ToolCallback delegate) {
        this.delegate = delegate;
    }

    /**
     * The tool this wraps.
     */
    public ToolCallback delegate() {
        return delegate;
    }

    @Override
    @NonNull
    public ToolDefinition getToolDefinition() {
        return delegate.getToolDefinition();
    }

    @Override
    @NonNull
    public ToolMetadata getToolMetadata() {
        return delegate.getToolMetadata();
    }

    @Override
    @NonNull
    public String call(@NonNull String toolInput) {
        return call(toolInput, null);
    }

    @Override
    @NonNull
    public String call(@NonNull String toolInput, @Nullable ToolContext toolContext) {
        return delegate.call(toolInput, toolContext) + NOTE;
    }
}
