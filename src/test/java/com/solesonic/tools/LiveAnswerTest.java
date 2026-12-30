package com.solesonic.tools;

import com.solesonic.service.pipeline.PipelineRunProgressService;
import com.solesonic.service.prompt.ChatStreamSupport;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.function.FunctionToolCallback;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Through a real {@link ChatClient} with its memory and tool loop, because what matters is what they do with the text:
 * shown once, as it is written, and saved as the turn's reply.
 */
class LiveAnswerTest {

    record Question(String question) {
    }

    private final LiveAnswer liveAnswer = new LiveAnswer();
    private final ChatMemory chatMemory = MessageWindowChatMemory.builder().build();
    private final AtomicInteger modelCalls = new AtomicInteger();

    /**
     * Calls the tools in its first round and writes "Rewritten." in any later one.
     */
    private final class Model implements ChatModel {
        private final List<ChatResponse> firstRound = new ArrayList<>();

        private Model(String textBefore, String... toolNames) {
            if (!textBefore.isEmpty()) {
                firstRound.add(new ChatResponse(List.of(new Generation(new AssistantMessage(textBefore)))));
            }

            List<AssistantMessage.ToolCall> calls = java.util.Arrays.stream(toolNames)
                    .map(name -> new AssistantMessage.ToolCall(name, "function", name, "{\"question\":\"q\"}"))
                    .toList();
            firstRound.add(new ChatResponse(List.of(new Generation(
                    AssistantMessage.builder().content("").toolCalls(calls).build(),
                    ChatGenerationMetadata.builder().finishReason("TOOL_CALLS").build()))));
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            return modelCalls.getAndIncrement() == 0 ? Flux.fromIterable(firstRound)
                    : Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("Rewritten.")))));
        }

        @Override
        public ChatOptions getOptions() {
            return ToolCallingChatOptions.builder().build();
        }
    }

    private static ToolCallback tool(String name, BiFunction<Question, ToolContext, String> action) {
        return FunctionToolCallback.builder(name, action).description(name).inputType(Question.class).build();
    }

    private Flux<String> turn(Model model, ToolCallback... tools) {
        ChatClient chatClient = ChatClient.builder(model, ObservationRegistry.NOOP, null, null,
                        ToolCallingAdvisor.builder().toolCallingManager(
                                new LiveAnswerToolCallingManager(ToolCallingManager.builder().build())))
                .defaultAdvisors(MessageChatMemoryAdvisor.builder(chatMemory).build())
                .build();

        return liveAnswer.mergedInto(ChatStreamSupport.contentFlux(chatClient.prompt()
                .user("Who won?")
                .tools(List.of(tools))
                .toolContext(Map.of(LiveAnswer.LIVE_ANSWER, liveAnswer))
                .advisors(advisors -> advisors.param(ChatMemory.CONVERSATION_ID, "chat"))
                .stream().chatResponse()));
    }

    private String saved() {
        Message last = chatMemory.get("chat").getLast();
        assertThat(last).isInstanceOf(AssistantMessage.class);
        return last.getText();
    }

    private static String writeAnswer(ToolContext toolContext) {
        LiveAnswer open = LiveAnswer.openIn(toolContext);

        if (open == null) {
            return "for the model";
        }

        open.add("Celtics ");
        open.add("won.");
        open.finish(List.of());
        return "written";
    }

    @Test
    void theToolsTextIsTheReplyShownOnceAndSaved() {
        StepVerifier.create(turn(new Model("", "ask"), tool("ask", (_, context) -> writeAnswer(context))))
                .expectNext("Celtics ", "won.")
                .expectComplete()
                .verify(Duration.ofSeconds(10));

        assertThat(modelCalls).hasValue(1);
        assertThat(saved()).isEqualTo("Celtics won.");
    }

    private static PipelineRunToolCallback deployTool(PipelineRunProgressService.Shown shown) {
        PipelineRunProgressService progress = org.mockito.Mockito.mock(PipelineRunProgressService.class);
        org.mockito.Mockito.when(progress.show(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(shown);
        return new PipelineRunToolCallback(tool("deploy", (_, _) -> "{}"), progress);
    }

    @Test
    void aStartedDeployEndsTheReplyWithoutAnyText() {
        StepVerifier.create(turn(new Model("", "deploy"), deployTool(PipelineRunProgressService.Shown.STARTED)))
                .expectComplete()
                .verify(Duration.ofSeconds(10));

        assertThat(modelCalls).hasValue(1);
    }

    @Test
    void anyOtherAnswerOfADeployToolIsPutIntoWordsByTheModel() {
        StepVerifier.create(turn(new Model("", "deploy"), deployTool(PipelineRunProgressService.Shown.CARD)))
                .expectNext("Rewritten.")
                .expectComplete()
                .verify(Duration.ofSeconds(10));
    }

    @Test
    void textIsShownWhileTheToolIsStillRunning() {
        CountDownLatch seen = new CountDownLatch(1);
        ToolCallback ask = tool("ask", (_, context) -> {
            LiveAnswer open = LiveAnswer.openIn(context);
            open.add("first");
            try {
                assertThat(seen.await(5, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException interrupted) {
                throw new IllegalStateException(interrupted);
            }
            open.finish(List.of());
            return "written";
        });

        StepVerifier.create(turn(new Model("", "ask"), ask).doOnNext(_ -> seen.countDown()))
                .expectNext("first")
                .expectComplete()
                .verify(Duration.ofSeconds(10));
    }

    @Test
    void textTheModelWroteFirstIsKeptApartInTheChatAndInMemory() {
        StepVerifier.create(turn(new Model("Let me ask.", "ask"), tool("ask", (_, context) -> writeAnswer(context))).reduce(String::concat))
                .expectNext("Let me ask.\n\nCeltics won.")
                .expectComplete()
                .verify(Duration.ofSeconds(10));

        assertThat(saved()).isEqualTo("Let me ask.\n\nCeltics won.");
    }

    @Test
    void besideAnotherToolTheModelWritesTheReply() {
        StepVerifier.create(turn(new Model("", "ask", "search"),
                        tool("ask", (_, context) -> writeAnswer(context)), tool("search", (_, _) -> "result")))
                .expectNext("Rewritten.")
                .expectComplete()
                .verify(Duration.ofSeconds(10));

        assertThat(saved()).isEqualTo("Rewritten.");
    }

    @Test
    void aToolThatWritesNothingLeavesTheReplyToTheModel() {
        StepVerifier.create(turn(new Model("", "ask"), tool("ask", (_, _) -> "The experts couldn't answer.")))
                .expectNext("Rewritten.")
                .expectComplete()
                .verify(Duration.ofSeconds(10));

        assertThat(modelCalls).hasValue(2);
    }
}
