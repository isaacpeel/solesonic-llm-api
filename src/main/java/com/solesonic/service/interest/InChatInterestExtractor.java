package com.solesonic.service.interest;

import com.solesonic.model.interest.InChatCandidates;
import com.solesonic.model.memory.UserMemory;
import com.solesonic.service.llm.UserLlmKeyService;
import com.solesonic.util.PromptQuoting;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.solesonic.config.openai.MemoryOpenAiConfig.MEMORY_CHAT_MODEL;

/**
 * Stage 2 of the in-chat offer funnel: the memory chat model (large-batch) names at most one topic and
 * quotes the user's own words for it. Asked only once the decision model has said a conversation likely
 * shows a lasting interest, on the user's own key, off the reply's path.
 */
@Service
public class InChatInterestExtractor {
    private final UserLlmKeyService userLlmKeyService;
    private final ChatClient memoryChatClient;
    private final String chatPrompt;

    public InChatInterestExtractor(UserLlmKeyService userLlmKeyService,
                                   @Qualifier(MEMORY_CHAT_MODEL) ChatModel memoryChatModel,
                                   @Value("classpath:prompts/interest-chat-prompt.st") Resource chatPromptResource) {
        this.userLlmKeyService = userLlmKeyService;
        this.memoryChatClient = ChatClient.create(memoryChatModel);
        this.chatPrompt = read(chatPromptResource);
    }

    /**
     * @param messages the user's recent messages, oldest first
     * @param memories the owner's own active facts and preferences
     * @param blocked  topic keys that must not be proposed
     */
    public InChatCandidates extract(UUID userId, List<String> messages, List<UserMemory> memories, Set<String> blocked) {
        return userLlmKeyService.asUser(userId, () -> memoryChatClient.prompt()
                .system(chatPrompt)
                .user(render(messages, memories, blocked))
                .call()
                .entity(InChatCandidates.class));
    }

    /**
     * Every message and memory is one line, its text quoted with every line break escaped, so nothing the
     * user wrote can start a line of its own. Topic keys are already reduced to {@code [a-z0-9.-]}.
     */
    static String render(List<String> messages, List<UserMemory> memories, Set<String> blocked) {
        StringBuilder rendered = new StringBuilder("User messages, oldest first:\n");

        for (String message : messages) {
            rendered.append("- ").append(PromptQuoting.quote(message)).append('\n');
        }

        rendered.append("\nKnown facts and preferences:\n");

        if (memories.isEmpty()) {
            rendered.append("(none)\n");
        }

        for (UserMemory memory : memories) {
            rendered.append("- id=").append(memory.getId())
                    .append(" kind=").append(memory.getKind())
                    .append(": ").append(PromptQuoting.quote(memory.getContent()))
                    .append('\n');
        }

        rendered.append("\nExcluded topics:\n");

        if (blocked.isEmpty()) {
            rendered.append("(none)\n");
        }

        for (String topicKey : blocked) {
            rendered.append("- ").append(topicKey).append('\n');
        }

        return rendered.toString();
    }

    private static String read(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
