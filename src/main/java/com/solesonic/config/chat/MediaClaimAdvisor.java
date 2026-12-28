package com.solesonic.config.chat;

import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static org.springframework.ai.chat.client.advisor.api.MemoryAdvisor.CONVERSATION_ID;

/**
 * Replaces a reply that claims an image or video no tool made with a call to the tool that makes it. Added per request,
 * only for a turn that asks for an image or video.
 * <p>
 * The turn's first model round is held back until it is complete. A round that calls any tool goes on as it is, and so
 * does a reply that claims nothing. A reply that does is dropped before the user or the chat history sees it, and the
 * model is asked again with only the media tools offered and one of them required. The rounds after a tool call are
 * streamed as usual: by then the reply has something to report.
 */
public class MediaClaimAdvisor implements StreamAdvisor {
    private static final Logger log = LoggerFactory.getLogger(MediaClaimAdvisor.class);

    /**
     * Beneath {@code ToolCallingAdvisor}, retrieval and chat memory, so a dropped reply never reaches them, and above
     * the note, merging, logging and metadata capture, so the second request is prepared, logged and counted like the first.
     */
    static final int ORDER = TrailingUserNoteAdvisor.ORDER - 1;

    static final String REQUIRED = "required";

    private final List<ToolCallback> mediaToolCallbacks;
    private final Predicate<String> claimsMedia;

    /**
     * @param mediaToolCallbacks the image and video tools this turn offers
     * @param claimsMedia        whether a reply claims an image or video; may block
     */
    public MediaClaimAdvisor(List<ToolCallback> mediaToolCallbacks, Predicate<String> claimsMedia) {
        this.mediaToolCallbacks = List.copyOf(mediaToolCallbacks);
        this.claimsMedia = claimsMedia;
    }

    @Override
    public @NonNull Flux<ChatClientResponse> adviseStream(@NonNull ChatClientRequest chatClientRequest,
                                                          StreamAdvisorChain streamAdvisorChain) {
        List<Message> messages = chatClientRequest.prompt().getInstructions();

        //A later round ends with a tool's result, not with the user's message.
        if (messages.isEmpty() || !(messages.getLast() instanceof UserMessage)
                || !(chatClientRequest.prompt().getOptions() instanceof OpenAiChatOptions openAiChatOptions)) {
            return streamAdvisorChain.nextStream(chatClientRequest);
        }

        //Taken first: a chain is used up by the call that runs it.
        StreamAdvisorChain secondAttempt = streamAdvisorChain.copy(this);

        return streamAdvisorChain.nextStream(chatClientRequest)
                .collectList()
                .flatMapMany(responses -> {
                    if (callsATool(responses)) {
                        return Flux.fromIterable(responses);
                    }

                    return Mono.fromCallable(() -> claimsMedia.test(text(responses)))
                            .subscribeOn(Schedulers.boundedElastic())
                            .flatMapMany(claimed -> {
                                if (!claimed) {
                                    return Flux.fromIterable(responses);
                                }

                                log.warn("Reply for chat {} claimed an image or video without a tool call; asking again with the tool required",
                                        chatClientRequest.context().get(CONVERSATION_ID));

                                return secondAttempt.nextStream(requiringMediaTool(chatClientRequest, openAiChatOptions));
                            });
                });
    }

    private ChatClientRequest requiringMediaTool(ChatClientRequest chatClientRequest, OpenAiChatOptions openAiChatOptions) {
        OpenAiChatOptions required = openAiChatOptions.mutate()
                .toolCallbacks(mediaToolCallbacks)
                .toolChoice(REQUIRED)
                .build();

        return chatClientRequest.mutate()
                .prompt(chatClientRequest.prompt().mutate().chatOptions(required).build())
                .build();
    }

    private static boolean callsATool(List<ChatClientResponse> responses) {
        return responses.stream()
                .map(ChatClientResponse::chatResponse)
                .anyMatch(chatResponse -> chatResponse != null && chatResponse.hasToolCalls());
    }

    private static String text(List<ChatClientResponse> responses) {
        return responses.stream()
                .map(ChatClientResponse::chatResponse)
                .filter(chatResponse -> chatResponse != null && chatResponse.getResult() != null)
                .map(ChatResponse::getResult)
                .map(Generation::getOutput)
                .map(AssistantMessage::getText)
                .filter(text -> text != null)
                .collect(Collectors.joining());
    }

    @Override
    public @NonNull String getName() {
        return MediaClaimAdvisor.class.getSimpleName();
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
