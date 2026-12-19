package com.solesonic.config.chat;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TrailingUserNoteAdvisorTest {

    private static final String SEPARATOR = System.lineSeparator() + System.lineSeparator();
    private static final String NOTE = "Call ask_experts first.";

    private static ChatClientRequest request(Prompt prompt) {
        return ChatClientRequest.builder().prompt(prompt).context(Map.of()).build();
    }

    @Test
    void theNoteEndsTheLastUserMessageOnly() {
        Prompt prompt = new Prompt(List.of(
                new SystemMessage("You are Izzy."),
                new UserMessage("Earlier question"),
                new AssistantMessage("Earlier answer"),
                new UserMessage("Tell me the NBA standings")));

        ChatClientRequest advised = new TrailingUserNoteAdvisor(NOTE).withNote(request(prompt));

        assertThat(advised.prompt().getInstructions())
                .extracting(message -> message.getText())
                .containsExactly("You are Izzy.", "Earlier question", "Earlier answer",
                        "Tell me the NBA standings" + SEPARATOR + NOTE);
    }

    @Test
    void theRequestItWasGivenIsLeftAsItWas() {
        Prompt prompt = new Prompt(List.of(new UserMessage("Tell me the NBA standings")));
        ChatClientRequest original = request(prompt);

        new TrailingUserNoteAdvisor(NOTE).withNote(original);

        assertThat(original.prompt().getInstructions().getFirst().getText()).isEqualTo("Tell me the NBA standings");
    }

    @Test
    void aPromptWithNoUserMessageIsUnchanged() {
        ChatClientRequest original = request(new Prompt(List.of(new SystemMessage("You are Izzy."))));

        assertThat(new TrailingUserNoteAdvisor(NOTE).withNote(original)).isSameAs(original);
    }

    @Test
    void itRunsAfterRetrievalAndBeforeTheMessagesAreMerged() {
        assertThat(TrailingUserNoteAdvisor.ORDER).isGreaterThan(0).isLessThan(UserMessageMergingAdvisor.ORDER);
    }
}
