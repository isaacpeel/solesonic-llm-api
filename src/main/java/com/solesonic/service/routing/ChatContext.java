package com.solesonic.service.routing;

import com.solesonic.service.chat.ChatMessageService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

/**
 * What an expert that takes part in the chat is told of it: everything said before the message, and the chat's latest files.
 * What there is none of is left out.
 */
@Component
class ChatContext {

    /**
     * Message metadata: the chat's latest files, by id, so they can be put on an issue or a model made from them. Never their
     * content, which the MCP server fetches as the user.
     */
    static final String ATTACHMENTS_KEY = "solesonic/attachments";

    /** Message metadata: the whole conversation before the message, oldest first. */
    static final String CONVERSATION_KEY = "solesonic/conversation";

    private final ChatMessageService chatMessageService;

    ChatContext(ChatMessageService chatMessageService) {
        this.chatMessageService = chatMessageService;
    }

    Map<String, Object> of(RoutingTurn turn) {
        List<Map<String, Object>> files = chatMessageService.latestAttachments(turn.chatId(), turn.userId()).stream()
                .map(attachment -> Map.<String, Object>of(
                        "id", attachment.id().toString(),
                        "fileName", StringUtils.defaultIfBlank(attachment.fileName(), "attachment"),
                        "contentType", attachment.contentType(),
                        "sizeBytes", attachment.fileSizeBytes()))
                .toList();

        List<Map<String, String>> conversation = chatMessageService.conversationSoFar(turn.chatId());
        Map<String, Object> context = new LinkedHashMap<>();

        if (!files.isEmpty()) {
            context.put(ATTACHMENTS_KEY, files);
        }

        if (!conversation.isEmpty()) {
            context.put(CONVERSATION_KEY, conversation);
        }

        return context;
    }
}
