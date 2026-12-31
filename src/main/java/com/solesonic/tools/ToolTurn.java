package com.solesonic.tools;

import org.springframework.ai.chat.model.ToolContext;

import java.util.UUID;

import static com.solesonic.mcp.client.IdentityToolCallback.USER_ID;
import static com.solesonic.service.prompt.PromptService.CHAT_ID;

/** Whose turn a tool is called in, and in which chat: from the server's own tool context, never from the model's arguments. */
record ToolTurn(UUID userId, UUID chatId) {

    static ToolTurn of(ToolContext toolContext) {
        if (toolContext.getContext().get(USER_ID) instanceof UUID userId && toolContext.getContext().get(CHAT_ID) instanceof UUID chatId) {
            return new ToolTurn(userId, chatId);
        }

        throw new IllegalStateException("No user or chat in the tool context");
    }
}
