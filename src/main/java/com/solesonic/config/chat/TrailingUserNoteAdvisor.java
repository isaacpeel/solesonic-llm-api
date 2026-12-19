package com.solesonic.config.chat;

import org.jspecify.annotations.NonNull;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;

/**
 * Appends a note to the end of the last user message, immediately before the model call, so it is the last thing the
 * model reads. Added per request, for one turn.
 * <p>
 * A note in the system prompt is read far from the question: Qwen4 ignored the {@code ask_experts} hint there for all
 * 16 expert questions of a 26-message set (2026-12-14), and followed the same hint at the end of the user message for
 * 16 of 16, with the other 10 messages unchanged. It is not a system message of its own after the user's, which some
 * chat templates reject. Nothing is persisted: user rows are saved before the turn starts, and
 * {@code DatabaseChatMemory} never saves a user message.
 */
public class TrailingUserNoteAdvisor implements CallAdvisor, StreamAdvisor {

    /**
     * Beneath the retrieval advisor (order 0) and chat memory, so the note follows the augmented question, and above
     * {@link UserMessageMergingAdvisor}, the exchange logging and metadata capture, so what is logged is what leaves.
     */
    static final int ORDER = UserMessageMergingAdvisor.ORDER - 1;

    private static final String SEPARATOR = System.lineSeparator() + System.lineSeparator();

    private final String note;

    public TrailingUserNoteAdvisor(String note) {
        this.note = note;
    }

    @Override
    public @NonNull ChatClientResponse adviseCall(@NonNull ChatClientRequest chatClientRequest,
                                                  CallAdvisorChain callAdvisorChain) {
        return callAdvisorChain.nextCall(withNote(chatClientRequest));
    }

    @Override
    public @NonNull Flux<ChatClientResponse> adviseStream(@NonNull ChatClientRequest chatClientRequest,
                                                          StreamAdvisorChain streamAdvisorChain) {
        return streamAdvisorChain.nextStream(withNote(chatClientRequest));
    }

    ChatClientRequest withNote(ChatClientRequest chatClientRequest) {
        List<Message> instructions = new ArrayList<>(chatClientRequest.prompt().getInstructions());

        for (int index = instructions.size() - 1; index >= 0; index--) {
            if (instructions.get(index) instanceof UserMessage userMessage) {
                String text = userMessage.getText();

                instructions.set(index, userMessage.mutate()
                        .text(text == null || text.isBlank() ? note : text + SEPARATOR + note)
                        .build());

                return chatClientRequest.mutate()
                        .prompt(chatClientRequest.prompt().mutate().messages(instructions).build())
                        .build();
            }
        }

        return chatClientRequest;
    }

    @Override
    public @NonNull String getName() {
        return TrailingUserNoteAdvisor.class.getSimpleName();
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
