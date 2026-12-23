package com.solesonic.tools;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.ArrayList;
import java.util.List;

/**
 * Ends the turn when a tool wrote the reply itself ({@link LiveAnswer}): its text becomes the tool loop's final
 * response, which is what chat memory saves, and the model isn't called again. Spring AI's own {@code returnDirect} is
 * fixed per tool before the call; whether an expert answered is only known after it.
 */
public class LiveAnswerToolCallingManager implements ToolCallingManager {
    private final ToolCallingManager delegate;

    public LiveAnswerToolCallingManager(ToolCallingManager delegate) {
        this.delegate = delegate;
    }

    @Override
    public List<ToolDefinition> resolveToolDefinitions(ToolCallingChatOptions chatOptions) {
        return delegate.resolveToolDefinitions(chatOptions);
    }

    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse) {
        if (!(prompt.getOptions() instanceof ToolCallingChatOptions options)
                || options.getToolContext() == null
                || !(options.getToolContext().get(LiveAnswer.LIVE_ANSWER) instanceof LiveAnswer liveAnswer)
                || toolCalls(chatResponse) != 1) {
            return delegate.executeToolCalls(prompt, chatResponse);
        }

        liveAnswer.open();

        try {
            ToolExecutionResult result = delegate.executeToolCalls(prompt, chatResponse);

            return liveAnswer.finished() ? reply(result, liveAnswer.text()) : result;
        } finally {
            liveAnswer.close();
        }
    }

    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse, ToolCallDecisions decisions) {
        return delegate.executeToolCalls(prompt, chatResponse, decisions);
    }

    private static long toolCalls(ChatResponse chatResponse) {
        return chatResponse.getResults().stream()
                .map(Generation::getOutput)
                .mapToLong(output -> output.getToolCalls().size())
                .sum();
    }

    private static ToolExecutionResult reply(ToolExecutionResult result, String text) {
        List<Message> history = new ArrayList<>(result.conversationHistory());

        if (!(history.getLast() instanceof ToolResponseMessage toolResponseMessage)) {
            return result;
        }

        List<ToolResponseMessage.ToolResponse> responses = toolResponseMessage.getResponses().stream()
                .map(response -> new ToolResponseMessage.ToolResponse(response.id(), response.name(), text))
                .toList();
        history.set(history.size() - 1, ToolResponseMessage.builder().responses(responses).build());

        return ToolExecutionResult.builder().conversationHistory(history).returnDirect(true).build();
    }
}
