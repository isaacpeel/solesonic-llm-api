package com.solesonic.tools;

import com.solesonic.service.pipeline.PipelineRunProgressService;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

import java.util.List;

/**
 * Shows the runs that a deploy tool answers with as progress cards in the chat. The card of a deploy that was just started
 * says all there is to say, so it ends the reply and the model writes nothing ({@link LiveAnswer}). For any other answer the
 * model is told about the card. Any call files the chat under "Deployments", also one that is declined or fails.
 */
public class PipelineRunToolCallback implements ToolCallback {

    static final String NOTE = System.lineSeparator() + System.lineSeparator()
            + "The user sees a card in this chat with the live progress of this run, its number, id, branch, commit and times, and "
            + "each agent's state. Reply in a sentence, and repeat none of that. Don't wait for the run or check it again in this reply: the card does.";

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
        if (toolContext == null) {
            return delegate.call(toolInput, null);
        }

        pipelineRunProgressService.fileChat(toolContext.getContext());

        String answer = delegate.call(toolInput, toolContext);
        PipelineRunProgressService.Shown shown = pipelineRunProgressService.show(answer, toolContext.getContext());
        LiveAnswer liveAnswer = LiveAnswer.openIn(toolContext);

        if (shown == PipelineRunProgressService.Shown.STARTED && liveAnswer != null) {
            liveAnswer.finish(List.of());
        }

        return shown == PipelineRunProgressService.Shown.NOTHING ? answer : answer + NOTE;
    }
}
