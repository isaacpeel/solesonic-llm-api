package com.solesonic.config.chat;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.function.FunctionToolCallback;
import reactor.core.publisher.Flux;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Through the real {@code ChatClient} chain and tool loop, over a scripted model.
 */
class MediaClaimAdvisorTest {

    private static final String CLAIM = "Here's the red truck with tinted windows.";

    private record Input(String prompt) {
    }

    private static final class ScriptedModel implements ChatModel {
        private final Deque<List<AssistantMessage>> rounds = new ArrayDeque<>();
        private final List<Prompt> prompts = new ArrayList<>();

        @SafeVarargs
        private ScriptedModel(List<AssistantMessage>... rounds) {
            this.rounds.addAll(List.of(rounds));
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            prompts.add(prompt);

            return Flux.fromIterable(rounds.removeFirst()).map(message -> new ChatResponse(List.of(new Generation(message))));
        }

        @Override
        public ChatOptions getOptions() {
            return OpenAiChatOptions.builder().model("auto").build();
        }

        private OpenAiChatOptions options(int round) {
            return (OpenAiChatOptions) prompts.get(round).getOptions();
        }
    }

    private final AtomicInteger images = new AtomicInteger();
    private final ToolCallback imageTool = tool("generate_image", images);
    private final ToolCallback searchTool = tool("web_search", new AtomicInteger());

    private static ToolCallback tool(String name, AtomicInteger calls) {
        return FunctionToolCallback.builder(name, (Input _) -> "done " + calls.incrementAndGet())
                .description(name)
                .inputType(Input.class)
                .build();
    }

    private static List<AssistantMessage> text(String... chunks) {
        return List.of(chunks).stream().map(AssistantMessage::new).toList();
    }

    private static List<AssistantMessage> imageCall() {
        return List.of(AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall("call-1", "function", "generate_image", "{\"prompt\":\"tint\"}")))
                .build());
    }

    private String reply(ScriptedModel model, boolean claims) {
        List<String> chunks = ChatClient.builder(model).build().prompt()
                .user("Give it tinted Windows")
                .tools(List.of(searchTool, imageTool))
                .advisors(new MediaClaimAdvisor(List.of(imageTool), _ -> claims))
                .options(OpenAiChatOptions.builder().model("auto").customHeaders(Map.of("Authorization", "Bearer k")))
                .stream()
                .content()
                .collectList()
                .block();

        return String.join("", chunks);
    }

    @Test
    void aFalseClaimIsDroppedAndTheToolIsRequired() {
        ScriptedModel model = new ScriptedModel(text("Here's the red truck ", "with tinted windows."), imageCall(), text("It's ready."));

        assertThat(reply(model, true)).isEqualTo("It's ready.").doesNotContain(CLAIM);
        assertThat(images).hasValue(1);

        assertThat(model.options(0).getToolChoice()).isNull();
        assertThat(model.options(1).getToolChoice()).isEqualTo("required");
        assertThat(model.options(1).getToolCallbacks()).containsExactly(imageTool);
        assertThat(model.options(1).getCustomHeaders()).containsEntry("Authorization", "Bearer k");
        assertThat(model.options(1).getModel()).isEqualTo("auto");
        assertThat(model.prompts.get(1).getInstructions().getLast()).isInstanceOf(UserMessage.class);
    }

    /**
     * The tool ran, so "it's ready" is true: requiring it again would generate without end.
     */
    @Test
    void theRoundAfterTheToolIsNeitherCheckedNorForced() {
        ScriptedModel model = new ScriptedModel(imageCall(), text("Here's your truck."));

        assertThat(reply(model, true)).isEqualTo("Here's your truck.");
        assertThat(images).hasValue(1);
        assertThat(model.options(1).getToolChoice()).isNull();
        assertThat(model.options(1).getToolCallbacks()).hasSize(2);
    }

    @Test
    void aReplyThatClaimsNothingIsLeftAlone() {
        ScriptedModel model = new ScriptedModel(text("Which side ", "of the truck?"));

        assertThat(reply(model, false)).isEqualTo("Which side of the truck?");
        assertThat(model.prompts).hasSize(1);
        assertThat(images).hasValue(0);
    }
}
