package com.solesonic.service.chat;

import com.solesonic.model.chat.ChatRequest;
import com.solesonic.model.chat.ModelCallMetadata;
import com.solesonic.model.chat.ResponseMetadata;
import com.solesonic.model.chat.attachment.ChatAttachmentDescription;
import com.solesonic.model.chat.attachment.ChatAttachmentSummary;
import com.solesonic.model.chat.history.Chat;
import com.solesonic.model.chat.history.ChatKind;
import com.solesonic.model.chat.history.ChatMessage;
import com.solesonic.model.image.GeneratedImageSummary;
import com.solesonic.model.video.GeneratedVideoSummary;
import com.solesonic.repository.chat.ChatMessageRepository;
import com.solesonic.repository.chat.ChatRepository;
import com.solesonic.service.chat.attachment.ChatAttachmentService;
import com.solesonic.service.image.GeneratedImageService;
import com.solesonic.service.model3d.Generated3dModelService;
import com.solesonic.service.pipeline.PipelineRunService;
import com.solesonic.service.video.GeneratedVideoService;
import com.solesonic.service.memory.UserMemoryService;
import com.solesonic.service.user.UserPreferencesService;
import com.solesonic.util.AttachmentContextFormatter;
import com.solesonic.util.SharedMessageText;
import com.solesonic.model.chat.ActivitySnapshot;
import com.solesonic.model.chat.ToolCallSummary;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.data.domain.Limit;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Service()
public class ChatMessageService {
    private static final Logger log =  LoggerFactory.getLogger(ChatMessageService.class);

    private static final String UNKNOWN_SENDER = "Someone";

    /**
     * About a quarter of what the agents' model can read. Almost every chat is far shorter; one with whole documents
     * pasted into it may not be.
     */
    static final int MAX_CONVERSATION_CHARACTERS = 1_000_000;

    private final ChatMessageRepository chatMessageRepository;
    private final ChatRepository chatRepository;
    private final UserPreferencesService userPreferencesService;
    private final ChatAttachmentService chatAttachmentService;
    private final ChatService chatService;
    private final GeneratedImageService generatedImageService;
    private final MediaToolCallReplay mediaToolCallReplay;
    private final GeneratedVideoService generatedVideoService;
    private final Generated3dModelService generated3dModelService;
    private final PipelineRunService pipelineRunService;
    private final UserMemoryService userMemoryService;

    public ChatMessageService(ChatMessageRepository chatMessageRepository,
                              ChatRepository chatRepository,
                              UserPreferencesService userPreferencesService,
                              ChatAttachmentService chatAttachmentService,
                              ChatService chatService,
                              GeneratedImageService generatedImageService,
                              MediaToolCallReplay mediaToolCallReplay,
                              GeneratedVideoService generatedVideoService,
                              Generated3dModelService generated3dModelService,
                              PipelineRunService pipelineRunService,
                              UserMemoryService userMemoryService) {
        this.chatMessageRepository = chatMessageRepository;
        this.chatRepository = chatRepository;
        this.userPreferencesService = userPreferencesService;
        this.chatAttachmentService = chatAttachmentService;
        this.chatService = chatService;
        this.generatedImageService = generatedImageService;
        this.mediaToolCallReplay = mediaToolCallReplay;
        this.generatedVideoService = generatedVideoService;
        this.generated3dModelService = generated3dModelService;
        this.pipelineRunService = pipelineRunService;
        this.userMemoryService = userMemoryService;
    }

    public ChatMessage save(ChatMessage message) {
        return save(message, null);
    }

    /**
     * @param senderUserId who sent the message, recorded only in a shared chat: a conversation's
     *                     messages are all its owner's, and a shared chat is the one place several
     *                     users write to the same transcript
     */
    private ChatMessage save(ChatMessage message, UUID senderUserId) {
        UUID chatId = message.getChatId();

        log.debug("Saving chat message with id {}", chatId);

        Chat chat = chatRepository.findById(chatId)
                .orElseThrow(() -> new IllegalStateException("Chat not found: " + chatId));

        if (chat.getKind() == ChatKind.SHARED && message.getMessageType() == MessageType.USER) {
            message.setSenderUserId(senderUserId);
        }

        //Routed through the service, not the repository, so a user's first-ever message
        //self-heals a missing preferences row instead of throwing. The result is unused — which
        //model actually answered is the server's to report, on responseMetadata — but the row still
        //has to exist before the turn goes on to read it.
        userPreferencesService.get(chat.getUserId());

        message.setTimestamp(ZonedDateTime.now());

        return chatMessageRepository.save(message);
    }

    /**
     * Persists the in-flight user message before the stream starts, so its id is known and can be
     * published on the {@code RUN_STARTED} event.
     * <p>
     * This is deliberately the caller's job rather than the chat memory advisor's: the advisor never
     * runs on the A2A route, so user messages were previously not persisted there at all.
     * {@link com.solesonic.config.chat.DatabaseChatMemory} skips {@code USER} messages to avoid
     * saving them twice.
     */
    @Transactional
    public ChatMessage saveUserMessage(UUID chatId, UUID userId, ChatRequest chatRequest) {
        ChatMessage chatMessage = new ChatMessage();
        chatMessage.setChatId(chatId);
        chatMessage.setMessageType(MessageType.USER);
        chatMessage.setMessage(chatRequest.chatMessage());

        if (CollectionUtils.isNotEmpty(chatRequest.commands())) {
            chatMessage.setCommands(chatRequest.commands());
        }

        ChatMessage saved = save(chatMessage, userId);
        chatRepository.touch(chatId, saved.getTimestamp());

        //Inside the transaction on purpose: a turn that cannot claim its attachments must not
        //persist a message either.
        chatAttachmentService.bind(userId, chatId, saved.getId(), chatRequest.attachmentIds());

        return saved;
    }

    /**
     * Deletes one message and everything stored under it: its attachments, the images generated on
     * its turn, and whatever was learned from it alone.
     * <p>
     * Scoped exactly as {@link ChatService#requireOwned(UUID)} is: a chat owned by someone else must
     * be indistinguishable from one that does not exist, and a message id from another chat must be
     * equally so — the second check is why {@code messageId} alone cannot be trusted, even after
     * ownership of {@code chatId} is established.
     */
    @Transactional
    public void delete(UUID chatId, UUID messageId) {
        UUID userId = chatService.requireOwned(chatId);

        ChatMessage chatMessage = chatMessageRepository.findById(messageId)
                .filter(message -> chatId.equals(message.getChatId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Chat message not found: " + messageId));

        if (chatMessage.getMessageType() == MessageType.SYSTEM) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "System messages cannot be deleted");
        }

        log.info("Deleting chat message {} from chat {}", messageId, chatId);

        chatAttachmentService.deleteForChatMessage(messageId);
        generatedImageService.deleteForChatMessage(messageId);
        generatedVideoService.deleteForChatMessage(messageId);
        generated3dModelService.deleteForChatMessage(messageId);
        pipelineRunService.deleteForChatMessage(messageId);
        userMemoryService.forgetChatMessage(chatId, messageId, userId);

        chatMessageRepository.delete(chatMessage);

        chatService.discardFinishedStream(chatId, userId);
    }

    public void updateElicitationResponse(UUID chatId, UUID elicitationId, Map<String, Object> elicitationResponse) {
        chatMessageRepository.findByChatIdAndElicitationId(chatId, elicitationId)
                .ifPresent(chatMessage -> {
                    chatMessage.setElicitationResponse(elicitationResponse);
                    chatMessageRepository.save(chatMessage);
                });
    }

    /**
     * Attaches token usage and timing to the assistant message {@link com.solesonic.config.chat.DatabaseChatMemory}
     * already wrote for this turn. This has to be an update rather than something the advisor sets
     * directly: {@code responseMetadata} isn't final until the whole stream completes, which is after
     * that row is saved. {@code since} is the turn's start time, not the message's — the caller has
     * no other way to name the row it wants, because the advisor never hands the id back.
     * <p>
     * The totals and the per-call breakdown are two columns and are written together, in the one
     * transaction, so a reader can never see a total without the calls that produced it.
     */
    @Transactional
    public void updateResponseMetadata(UUID chatId,
                                       ZonedDateTime since,
                                       ResponseMetadata responseMetadata,
                                       List<ModelCallMetadata> responseMetadataCalls) {
        chatMessageRepository
                .findFirstByChatIdAndMessageTypeAndTimestampGreaterThanEqualOrderByTimestampDesc(chatId, MessageType.ASSISTANT, since)
                .ifPresent(chatMessage -> {
                    chatMessage.setResponseMetadata(responseMetadata);
                    chatMessage.setResponseMetadataCalls(responseMetadataCalls);
                    chatMessageRepository.save(chatMessage);
                });
    }

    /**
     * Attaches the turn's finished tool calls to its assistant message, found the same way
     * {@link #updateResponseMetadata} finds it.
     */
    @Transactional
    public void updateToolCalls(UUID chatId, ZonedDateTime since, List<ToolCallSummary> toolCalls) {
        chatMessageRepository
                .findFirstByChatIdAndMessageTypeAndTimestampGreaterThanEqualOrderByTimestampDesc(chatId, MessageType.ASSISTANT, since)
                .ifPresent(chatMessage -> {
                    chatMessage.setToolCalls(toolCalls);
                    chatMessageRepository.save(chatMessage);
                });
    }

    /**
     * Keeps the cards the turn showed on its assistant message, found the same way {@link #updateResponseMetadata} finds it.
     */
    @Transactional
    public void updateActivities(UUID chatId, ZonedDateTime since, List<ActivitySnapshot> activities) {
        chatMessageRepository
                .findFirstByChatIdAndMessageTypeAndTimestampGreaterThanEqualOrderByTimestampDesc(chatId, MessageType.ASSISTANT, since)
                .ifPresent(chatMessage -> {
                    chatMessage.setActivities(activities);
                    chatMessageRepository.save(chatMessage);
                });
    }

    /**
     * Records the turn's trace on every assistant message it saved: an agent turn that asked the user
     * something saved one per prompt and one for the rest.
     */
    @Transactional
    public void updateTraceId(UUID chatId, ZonedDateTime since, String traceId) {
        chatMessageRepository.updateTraceId(chatId, MessageType.ASSISTANT, since, traceId);
    }

    /**
     * Reads back what {@link #updateResponseMetadata} recorded for a turn, by the same {@code since}
     * the caller wrote it with.
     * <p>
     * The {@code RUN_FINISHED} frame needs this because it builds its message from scratch rather than from
     * the persisted row — without it the accounting reaches chat history but is null on the frame a
     * client finalises the turn with. Null means no chat model reported on the turn: an A2A
     * delegation, or a turn that ended before any usage arrived.
     */
    @Transactional(readOnly = true)
    public ResponseMetadata responseMetadata(UUID chatId, ZonedDateTime since) {
        return chatMessageRepository
                .findFirstByChatIdAndMessageTypeAndTimestampGreaterThanEqualOrderByTimestampDesc(chatId, MessageType.ASSISTANT, since)
                .map(ChatMessage::getResponseMetadata)
                .orElse(null);
    }

    /**
     * The per-call breakdown counterpart to {@link #responseMetadata}, for the same reason and by the
     * same lookup: the {@code RUN_FINISHED} frame's message is built from scratch, so
     * {@code responseMetadataCalls} has to be read back explicitly or it stays null on that frame even
     * though the persisted row carries it.
     */
    @Transactional(readOnly = true)
    public List<ModelCallMetadata> responseMetadataCalls(UUID chatId, ZonedDateTime since) {
        return chatMessageRepository
                .findFirstByChatIdAndMessageTypeAndTimestampGreaterThanEqualOrderByTimestampDesc(chatId, MessageType.ASSISTANT, since)
                .map(ChatMessage::getResponseMetadataCalls)
                .orElse(null);
    }

    /**
     * The id of the turn's persisted assistant message, by the same lookup as {@link #responseMetadata}.
     * The {@code RUN_FINISHED} frame carries it so a client can act on the message (e.g. animate one of
     * its images) without reloading the chat. Null when the turn persisted no assistant message.
     */
    @Transactional(readOnly = true)
    public UUID assistantMessageId(UUID chatId, ZonedDateTime since) {
        return chatMessageRepository
                .findFirstByChatIdAndMessageTypeAndTimestampGreaterThanEqualOrderByTimestampDesc(chatId, MessageType.ASSISTANT, since)
                .map(ChatMessage::getId)
                .orElse(null);
    }

    /**
     * A shared session's whole transcript, as every participant reads it. The caller has already
     * checked the reader takes part; shared chats are bounded by their session, so this is not paged.
     */
    @Transactional(readOnly = true)
    public List<ChatMessage> sharedTranscript(UUID chatId) {
        List<ChatMessage> chatMessages = chatMessageRepository.findByChatId(chatId);

        //Every participant's attachments, as the private transcript carries its owner's: the room reads
        //the files anyone sent. References, never bytes. One query for the chat, not one per message.
        Map<UUID, List<ChatAttachmentSummary>> attachmentsByMessageId = chatAttachmentService.forChat(chatId)
                .stream()
                .collect(Collectors.groupingBy(ChatAttachmentSummary::chatMessageId));

        //References, never bytes: a conversation's reply can carry an image, and a reload must show it
        //as the live frame did. One query for the chat, not one per message.
        Map<UUID, List<GeneratedImageSummary>> generatedImagesByMessageId = generatedImageService.forChat(chatId)
                .stream()
                .collect(Collectors.groupingBy(GeneratedImageSummary::chatMessageId));

        Map<UUID, List<GeneratedVideoSummary>> generatedVideosByMessageId = generatedVideoService.forChat(chatId)
                .stream()
                .collect(Collectors.groupingBy(GeneratedVideoSummary::chatMessageId));

        Map<UUID, List<Map<String, Object>>> generated3dModelsByMessageId = generated3dModelService.byMessageId(chatId);

        for (ChatMessage chatMessage : chatMessages) {
            chatMessage.setAttachments(attachmentsByMessageId.getOrDefault(chatMessage.getId(), List.of()));
            chatMessage.setGeneratedImages(generatedImagesByMessageId.getOrDefault(chatMessage.getId(), List.of()));
            chatMessage.setGeneratedVideos(generatedVideosByMessageId.getOrDefault(chatMessage.getId(), List.of()));
            chatMessage.setGenerated3dModels(generated3dModelsByMessageId.getOrDefault(chatMessage.getId(), List.of()));

            redactForRoom(chatMessage);
        }

        return chatMessages;
    }

    /**
     * What a shared chat's readers may see of a message's accounting: the token and timing summary, but not
     * the proxy's call id or the model server's address, which are the sender's deployment and not the
     * room's business. Every path that hands a shared chat's messages to a reader goes through here: the
     * transcript, and the history list and search.
     */
    public static void redactForRoom(ChatMessage chatMessage) {
        if (chatMessage.getResponseMetadataCalls() != null) {
            chatMessage.setResponseMetadataCalls(chatMessage.getResponseMetadataCalls().stream()
                    .map(call -> call.withLiteLlm(null))
                    .toList());
        }
    }

    /**
     * The summaries of the attachments one message was sent with, for the live echo of a shared run. Read
     * after {@link #saveUserMessage}, which has bound them, so they are the rows the transcript will show.
     */
    @Transactional(readOnly = true)
    public List<ChatAttachmentSummary> attachmentSummaries(UUID chatId, Set<UUID> attachmentIds) {
        if (CollectionUtils.isEmpty(attachmentIds)) {
            return List.of();
        }

        return chatAttachmentService.forChatAndIds(chatId, attachmentIds);
    }

    /**
     * The files a request about "this file" means: those of the message being answered, which is already saved, or
     * else of the newest earlier one that had any.
     */
    @Transactional(readOnly = true)
    public List<ChatAttachmentSummary> latestAttachments(UUID chatId, UUID userId) {
        return chatAttachmentService.latestForChat(chatId, userId);
    }

    /**
     * Who sent the latest user message of a chat: in a shared conversation, the sender of the run in
     * progress.
     */
    @Transactional(readOnly = true)
    public Optional<UUID> lastUserSender(UUID chatId) {
        return chatMessageRepository.findByChatIdAndMessageTypeOrderByTimestampDesc(chatId, MessageType.USER, Limit.of(1)).stream()
                .map(ChatMessage::getSenderUserId)
                .filter(Objects::nonNull)
                .findFirst();
    }

    /**
     * The text of a chat's latest reply, whoever wrote it.
     */
    @Transactional(readOnly = true)
    public Optional<String> lastReply(UUID chatId) {
        return chatMessageRepository.findByChatIdAndMessageTypeOrderByTimestampDesc(chatId, MessageType.ASSISTANT, Limit.of(1)).stream()
                .map(ChatMessage::getMessage)
                .filter(Objects::nonNull)
                .findFirst();
    }

    /**
     * A private chat before the message being answered, for an agent that takes part in it: what was typed and
     * answered, what its images show, and every card the user was asked to approve, with their answer. Progress and
     * other notices are left out. Oldest first; of a chat longer than {@link #MAX_CONVERSATION_CHARACTERS}, the
     * newest part.
     */
    @Transactional(readOnly = true)
    public List<Map<String, String>> conversationSoFar(UUID chatId) {
        List<ChatMessage> chatMessages = chatMessageRepository.findByChatId(chatId);
        int current = chatMessages.size() - 1;

        while (current >= 0 && chatMessages.get(current).getMessageType() != MessageType.USER) {
            current--;
        }

        if (current <= 0) {
            return List.of();
        }

        Map<UUID, List<ChatAttachmentDescription>> descriptions = chatAttachmentService.descriptions(chatId).stream()
                .collect(Collectors.groupingBy(ChatAttachmentDescription::chatMessageId));
        LinkedList<Map<String, String>> conversation = new LinkedList<>();
        int characters = 0;

        for (ChatMessage chatMessage : chatMessages.subList(0, current).reversed()) {
            String role = switch (chatMessage.getMessageType()) {
                case USER -> "user";
                case ASSISTANT -> "assistant";
                default -> chatMessage.getElicitationId() == null ? null : "card";
            };

            String cards = "assistant".equals(role) ? StringUtils.defaultString(mediaToolCallReplay.said(chatMessage.getActivities())) : "";

            if (role == null || (StringUtils.isBlank(chatMessage.getMessage()) && cards.isEmpty())) {
                continue;
            }

            String text = switch (role) {
                case "user" -> AttachmentContextFormatter.prepend(chatMessage.getMessage(),
                        descriptions.getOrDefault(chatMessage.getId(), List.of()));
                case "card" -> chatMessage.getMessage() + " Their answer: " + cardAnswer(chatMessage.getElicitationResponse());
                default -> cards + StringUtils.defaultString(chatMessage.getMessage());
            };

            characters += text.length();

            if (characters > MAX_CONVERSATION_CHARACTERS) {
                break;
            }

            conversation.addFirst(Map.of("role", role, "text", text));
        }

        return List.copyOf(conversation);
    }

    private static String cardAnswer(@Nullable Map<String, Object> response) {
        if (response == null) {
            return "none";
        }

        String summary = response.get("summary") instanceof String given ? StringUtils.stripEnd(given, ", ") : "";

        return StringUtils.defaultIfBlank(summary, String.valueOf(response.get("action")));
    }

    public List<Message> findByChatId(UUID chatId) {
        return findByChatId(chatId, null);
    }

    /**
     * {@link #findByChatId(UUID)} for a shared conversation, where each user message reaches the model
     * as {@code "<name>: <text>"}. The name comes from {@code participantNames} by the message's sender,
     * or is "Someone" for a sender not in it. The prefix is for the model only: no stored row has it.
     *
     * @param participantNames names by user id, or null for a chat whose messages are not attributed
     */
    public List<Message> findByChatId(UUID chatId, Map<UUID, String> participantNames) {
        List<ChatMessage> chatMessages = chatMessageRepository.findByChatId(chatId);

        // The in-flight user message is persisted before the stream starts, and the chat memory
        // advisor supplies it again as the live user message. Without dropping it here the model
        // would see the current turn twice, every turn.
        if (CollectionUtils.isNotEmpty(chatMessages)
                && chatMessages.getLast().getMessageType() == MessageType.USER) {
            chatMessages = chatMessages.subList(0, chatMessages.size() - 1);
        }

        if(CollectionUtils.isNotEmpty(chatMessages)) {
            List<Message> messages = new ArrayList<>(chatMessages.size());

            // Image context has to be replayed, or a follow-up question about an attached image
            // reaches the model with no idea an image was ever involved. One query per chat, not
            // per message; the descriptions were generated when the image was first sent, so this
            // never calls the vision model.
            Map<UUID, List<ChatAttachmentDescription>> descriptionsByMessageId = chatAttachmentService
                    .descriptions(chatId)
                    .stream()
                    .collect(Collectors.groupingBy(ChatAttachmentDescription::chatMessageId));

            //An image used only as a reference has no description to replay, so it is named instead:
            //otherwise a later turn would not know an image was ever sent.
            Map<UUID, List<ChatAttachmentSummary>> undescribedByMessageId = chatAttachmentService
                    .undescribedImages(chatId)
                    .stream()
                    .collect(Collectors.groupingBy(ChatAttachmentSummary::chatMessageId));

            Map<UUID, List<Message>> mediaCallsByMessageId = mediaToolCallReplay.byMessageId(chatId);

            for(ChatMessage chatMessage : chatMessages) {
                // Every persisted SYSTEM row is a UI-only notification (cancellation, progress,
                // failure, elicitation prompt) rather than a real conversation turn — the actual
                // system prompt is rebuilt fresh per turn in PromptService and never stored as a
                // row. Replaying one back to the model puts a system-role message outside position
                // zero, which some chat templates (via litellm) reject outright.
                if (chatMessage.getMessageType() == MessageType.SYSTEM) {
                    continue;
                }

                String messageText = chatMessage.getMessage();

                Message message;
                switch (chatMessage.getMessageType()) {
                    case USER -> {
                        assert messageText != null;

                        // Adjacent to the user message it describes, not merged into it — the same
                        // shape the live turn builds in PromptService, so a replayed turn and the
                        // turn that produced it look identical to the model.
                        String imageContext = imageContext(
                                descriptionsByMessageId.getOrDefault(chatMessage.getId(), List.of()),
                                undescribedByMessageId.getOrDefault(chatMessage.getId(), List.of()));

                        if (imageContext != null) {
                            messages.add(new UserMessage(imageContext));
                        }

                        message = new UserMessage(participantNames == null
                                ? messageText
                                : SharedMessageText.forModel(senderName(participantNames, chatMessage.getSenderUserId()), messageText));
                    }
                    case ASSISTANT -> {
                        assert messageText != null;

                        // Ahead of the reply they led to. Without them the history shows pictures appearing
                        // because the reply says so, and the model answers the next request the same way.
                        messages.addAll(mediaCallsByMessageId.getOrDefault(chatMessage.getId(), List.of()));

                        messages.addAll(mediaToolCallReplay.activities(chatMessage.getActivities()));

                        //A reply that was only a card: its call and result above say what it was.
                        if (messageText.isBlank()) {
                            continue;
                        }

                        message = new AssistantMessage(messageText);
                    }
                    default -> throw new IllegalStateException(
                            "Unexpected message type in chat history: " + chatMessage.getMessageType());
                }

                messages.add(message);
            }

            return messages;
        }

        return List.of();
    }

    private static String senderName(Map<UUID, String> participantNames, UUID senderUserId) {
        String name = senderUserId == null ? null : participantNames.get(senderUserId);

        return name == null ? UNKNOWN_SENDER : name;
    }

    /**
     * The described images first, then the ones never described, as one block ahead of the user message.
     *
     * @return the block, or null when the message carried no image
     */
    private static String imageContext(List<ChatAttachmentDescription> descriptions, List<ChatAttachmentSummary> undescribedImages) {
        String describedContext = AttachmentContextFormatter.context(descriptions);
        String undescribedContext = AttachmentContextFormatter.referenceHistoryContext(undescribedImages);

        if (undescribedContext == null) {
            return describedContext;
        }

        if (describedContext == null) {
            return undescribedContext;
        }

        return describedContext + System.lineSeparator() + undescribedContext;
    }
}
