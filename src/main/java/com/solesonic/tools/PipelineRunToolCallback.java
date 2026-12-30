package com.solesonic.tools;

import com.solesonic.service.pipeline.PipelineRunProgressService;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

/**
 * Shows the runs that a deploy tool answers with as progress cards in the chat, and tells the model so.
 */
public class PipelineRunToolCallback implements ToolCallback {

    static final String NOTE = System.lineSeparator() + System.lineSeparator()
            + "The user sees a card in this chat with the live progress of this run and each agent's state. Reply in a sentence "
            + "or two, and don't list the agents' states. Don't wait for the run or check it again in this reply: the card does. If the "
            + "user asked for more deploys after this one, say which is next and that they can ask for it when the card says this one "
            + "is finished.";

    private final ToolCallback delegate;
    private final PipelineRunProgressService pipelineRunProgressService;

    public PipelineRunToolCallback(ToolCallback delegate, PipelineRunProgressService pipelineRunProgressService) {
        this.delegate = delegate;
        this.pipelineRunProgressService = pipelineRunProgressService;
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
        String answer = delegate.call(toolInput, toolContext);

        return toolContext != null && pipelineRunProgressService.show(answer, toolContext.getContext()) ? answer + NOTE : answer;
    }
}
