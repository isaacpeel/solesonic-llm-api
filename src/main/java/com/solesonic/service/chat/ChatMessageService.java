package com.solesonic.service.chat;

import com.solesonic.model.chat.ChatRequest;
import com.solesonic.model.chat.ModelCallMetadata;
import com.solesonic.model.chat.ResponseMetadata;
import com.solesonic.model.chat.attachment.ChatAttachmentDescription;
import com.solesonic.model.chat.attachment.ChatAttachmentSummary;
import com.solesonic.model.chat.history.Chat;
import com.solesonic.model.chat.history.ChatKind;
import com.solesonic.model.chat.history.ChatMessage;
import com.solesonic.model.chat.history.HistoryEntry;
import com.solesonic.model.image.GeneratedImageSummary;
import com.solesonic.repository.chat.ChatMessageRepository;
import com.solesonic.repository.chat.ChatRepository;
import com.solesonic.service.chat.attachment.ChatAttachmentService;
import com.solesonic.service.image.GeneratedImageService;
import com.solesonic.service.memory.UserMemoryService;
import com.solesonic.service.user.UserPreferencesService;
import com.solesonic.util.AttachmentContextFormatter;
import com.solesonic.util.SharedMessageText;
import com.solesonic.model.chat.ToolCallSummary;
import org.apache.commons.collections4.CollectionUtils;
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
    private static final String CONTEXT_SEPARATOR = System.lineSeparator() + System.lineSeparator();
    private final ChatMessageRepository chatMessageRepository;
    private final ChatRepository chatRepository;
    private final UserPreferencesService userPreferencesService;
    private final ChatAttachmentService chatAttachmentService;
    private final ChatService chatService;
    private final GeneratedImageService generatedImageService;
    private final UserMemoryService userMemoryService;
    private final ConversationSessionCleanup conversationSessionCleanup;

    public ChatMessageService(ChatMessageRepository chatMessageRepository,
                              ChatRepository chatRepository,
                              UserPreferencesService userPreferencesService,
                              ChatAttachmentService chatAttachmentService,
                              ChatService chatService,
                              GeneratedImageService generatedImageService,
                              UserMemoryService userMemoryService,
                              ConversationSessionCleanup conversationSessionCleanup) {
        this.chatMessageRepository = chatMessageRepository;
        this.chatRepository = chatRepository;
        this.userPreferencesService = userPreferencesService;
        this.chatAttachmentService = chatAttachmentService;
        this.chatService = chatService;
        this.generatedImageService = generatedImageService;
        this.userMemoryService = userMemoryService;
        this.conversationSessionCleanup = conversationSessionCleanup;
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
     * This is deliberately the caller's job rather than the session advisors': they never run on the
     * A2A route. They store the live message in the model's session, never here.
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

        //Inside the transaction on purpose: a turn that cannot claim its attachments must not
        //persist a message either.
        chatAttachmentService.bind(userId, chatId, saved.getId(), chatRequest.attachmentIds());

        return saved;
    }

    /**
     * Deletes one message and everything stored under it: its attachments, the images generated on
     * its turn, and whatever was learned from it alone. The model forgets it too: the session's log
     * is append-only, so the chat's session is dropped and its next turn rebuilds it.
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

        log.info("Deleting chat message {} from chat {}", messageId, chatId);

        chatAttachmentService.deleteForChatMessage(messageId);
        generatedImageService.deleteForChatMessage(messageId);
        userMemoryService.forgetChatMessage(chatId, messageId, userId);

        chatMessageRepository.delete(chatMessage);

        conversationSessionCleanup.forget(chatId);
    }

    public void updateElicitationResponse(UUID chatId, UUID elicitationId, Map<String, Object> elicitationResponse) {
        chatMessageRepository.findByChatIdAndElicitationId(chatId, elicitationId)
                .ifPresent(chatMessage -> {
                    chatMessage.setElicitationResponse(elicitationResponse);
                    chatMessageRepository.save(chatMessage);
                });
    }

    /**
     * Attaches token usage and timing to the assistant message {@link #saveAssistantReply} wrote for
     * this turn, by its id, so a concurrent turn in the same chat can never receive it.
     * <p>
     * The totals and the per-call breakdown are two columns and are written together, in the one
     * transaction, so a reader can never see a total without the calls that produced it.
     */
    @Transactional
    public void updateResponseMetadata(UUID chatId,
                                       UUID chatMessageId,
                                       ResponseMetadata responseMetadata,
                                       List<ModelCallMetadata> responseMetadataCalls) {
        chatMessageRepository.findById(chatMessageId)
                .filter(chatMessage -> chatId.equals(chatMessage.getChatId()))
                .ifPresent(chatMessage -> {
                    chatMessage.setResponseMetadata(responseMetadata);
                    chatMessage.setResponseMetadataCalls(responseMetadataCalls);
                    chatMessageRepository.save(chatMessage);
                });
    }

    /**
     * Attaches the turn's finished tool calls to its assistant message, found as the newest assistant
     * row written since the turn started: the caller does not know the row's id.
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
     * Reads back what {@link #updateResponseMetadata} recorded for a turn, as the newest assistant row
     * written since the turn started.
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

        for (ChatMessage chatMessage : chatMessages) {
            chatMessage.setAttachments(attachmentsByMessageId.getOrDefault(chatMessage.getId(), List.of()));
            chatMessage.setGeneratedImages(generatedImagesByMessageId.getOrDefault(chatMessage.getId(), List.of()));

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
     * Saves the reply of a turn the session advisors ran. This is the only place such a row is
     * written: the user's history is written by this code, never by a session write.
     *
     * @param sessionEventId what the session knows about the reply, see
     *                       {@link com.solesonic.model.chat.history.SessionLinks}, or null when it
     *                       holds no assistant message for it and the next turn must copy it
     * @return the saved row, or empty when the reply had no text
     */
    @Transactional
    public Optional<ChatMessage> saveAssistantReply(UUID chatId, String text, String sessionEventId) {
        String sanitizedText = sanitize(text);

        if (sanitizedText == null) {
            return Optional.empty();
        }

        ChatMessage chatMessage = new ChatMessage();
        chatMessage.setChatId(chatId);
        chatMessage.setMessageType(MessageType.ASSISTANT);
        chatMessage.setMessage(sanitizedText);
        chatMessage.setSessionEventId(sessionEventId);

        return Optional.of(save(chatMessage));
    }

    private static String sanitize(String text) {
        if (text == null) {
            return null;
        }

        String trimmed = text.trim();

        if (trimmed.isEmpty()) {
            return null;
        }

        return trimmed;
    }

    /**
     * Turns {@code USER} and {@code ASSISTANT} rows of one chat into the messages the model reads, one
     * message per row, in the order given. {@code SYSTEM} rows are UI-only notifications and are
     * skipped: replaying one puts a system-role message outside position zero, which some chat
     * templates reject.
     * <p>
     * A user row's image context — its described images, then the ones only named — is joined into the
     * same message ahead of the user's words, with a blank line between, exactly as
     * {@code UserMessageMergingAdvisor} sends a live turn. One message per row keeps a context and its
     * question on the same side of any window cut, and keeps the session's turn count honest. The
     * descriptions are read in one query per chat and were generated when the image was first sent, so
     * this never calls the vision model.
     * <p>
     * In a shared conversation each user message reaches the model as {@code "<name>: <text>"}, the
     * name by the message's sender, or "Someone" for a sender not in {@code participantNames}. The
     * prefix is for the model only: no stored row has it.
     *
     * @param participantNames names by user id, or null for a chat whose messages are not attributed
     */
    @Transactional(readOnly = true)
    public List<HistoryEntry> historyEntries(UUID chatId, List<ChatMessage> chatMessages, Map<UUID, String> participantNames) {
        if (CollectionUtils.isEmpty(chatMessages)) {
            return List.of();
        }

        Map<UUID, List<ChatAttachmentDescription>> descriptionsByMessageId = chatAttachmentService
                .descriptions(chatId)
                .stream()
                .collect(Collectors.groupingBy(ChatAttachmentDescription::chatMessageId));

        Map<UUID, List<ChatAttachmentSummary>> undescribedByMessageId = chatAttachmentService
                .undescribedImages(chatId)
                .stream()
                .collect(Collectors.groupingBy(ChatAttachmentSummary::chatMessageId));

        List<HistoryEntry> historyEntries = new ArrayList<>(chatMessages.size());

        for (ChatMessage chatMessage : chatMessages) {
            String messageText = Objects.requireNonNullElse(chatMessage.getMessage(), "");

            Message message = switch (chatMessage.getMessageType()) {
                case USER -> {
                    String text = participantNames == null
                            ? messageText
                            : SharedMessageText.forModel(senderName(participantNames, chatMessage.getSenderUserId()), messageText);

                    String imageContext = imageContext(
                            descriptionsByMessageId.getOrDefault(chatMessage.getId(), List.of()),
                            undescribedByMessageId.getOrDefault(chatMessage.getId(), List.of()));

                    yield new UserMessage(imageContext == null ? text : imageContext + CONTEXT_SEPARATOR + text);
                }
                case ASSISTANT -> new AssistantMessage(messageText);
                default -> null;
            };

            if (message != null) {
                historyEntries.add(new HistoryEntry(chatMessage, message));
            }
        }

        return historyEntries;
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
