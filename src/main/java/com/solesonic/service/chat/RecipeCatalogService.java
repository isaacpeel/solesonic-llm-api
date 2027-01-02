package com.solesonic.service.chat;

import com.solesonic.model.a2a.A2AActivityExtension;
import com.solesonic.model.chat.ActivitySnapshot;
import com.solesonic.model.chat.RecipeCatalogRequest;
import com.solesonic.model.chat.group.ChatGroup;
import com.solesonic.model.chat.history.ChatMessage;
import com.solesonic.repository.chat.ChatMessageRepository;
import com.solesonic.repository.chat.ChatRepository;
import com.solesonic.service.interest.InterestChatWriter;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The user's recipe catalog: a conversation group in which each saved recipe card is a chat of its own.
 */
@Service
public class RecipeCatalogService {
    private static final Logger log = LoggerFactory.getLogger(RecipeCatalogService.class);

    static final String GROUP_NAME = "Recipes";
    private static final String SINGULAR_GROUP_NAME = "Recipe";
    static final String MESSAGE = "Saved to your recipe catalog.";
    private static final int MAX_NAME_LENGTH = 255;

    private final ChatService chatService;
    private final ChatGroupService chatGroupService;
    private final ChatRepository chatRepository;
    private final ChatMessageRepository chatMessageRepository;
    private final InterestChatWriter chatWriter;

    public RecipeCatalogService(ChatService chatService,
                                ChatGroupService chatGroupService,
                                ChatRepository chatRepository,
                                ChatMessageRepository chatMessageRepository,
                                InterestChatWriter chatWriter) {
        this.chatService = chatService;
        this.chatGroupService = chatGroupService;
        this.chatRepository = chatRepository;
        this.chatMessageRepository = chatMessageRepository;
        this.chatWriter = chatWriter;
    }

    /** The ids of the recipe cards in the caller's recipe group. */
    @Transactional(readOnly = true)
    public List<String> cardIds() {
        return existingRecipeGroup()
                .map(chatGroup -> chatRepository.findCardIdsInGroup(chatGroup.getUserId(), chatGroup.getId(), A2AActivityExtension.RECIPE))
                .orElseGet(List::of);
    }

    /**
     * Copies a recipe card from one of the caller's chats into their recipe group, which is created when they have none. The card
     * is read from the stored chat rather than taken from the client. Adding a card that is already in the group changes nothing.
     */
    @Transactional
    public void add(RecipeCatalogRequest recipeCatalogRequest) {
        UUID userId = chatService.requireOwned(recipeCatalogRequest.chatId());
        ActivitySnapshot recipe = recipe(recipeCatalogRequest);
        ChatGroup chatGroup = recipeGroup();

        if (chatRepository.existsCardInGroup(userId, chatGroup.getId(), recipe.messageId())) {
            return;
        }

        String name = StringUtils.abbreviate(Objects.toString(recipe.content().get("title"), GROUP_NAME), MAX_NAME_LENGTH);
        UUID savedChatId = chatWriter.write(userId, name, chatGroup.getId(), MESSAGE, List.of(recipe), ZonedDateTime.now()).getId();

        log.info("Added recipe card {} to group {} as chat {}", recipe.messageId(), chatGroup.getId(), savedChatId);
    }

    private ActivitySnapshot recipe(RecipeCatalogRequest recipeCatalogRequest) {
        return chatMessageRepository.findByChatId(recipeCatalogRequest.chatId()).stream()
                .map(ChatMessage::getActivities)
                .filter(Objects::nonNull)
                .flatMap(List::stream)
                .filter(activity -> A2AActivityExtension.RECIPE.equals(activity.activityType()))
                .filter(activity -> activity.messageId().equals(recipeCatalogRequest.cardId()))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Recipe card not found"));
    }

    private ChatGroup recipeGroup() {
        return existingRecipeGroup().orElseGet(() -> chatGroupService.create(GROUP_NAME));
    }

    private Optional<ChatGroup> existingRecipeGroup() {
        return chatGroupService.get().stream()
                .filter(chatGroup -> GROUP_NAME.equalsIgnoreCase(chatGroup.getName())
                        || SINGULAR_GROUP_NAME.equalsIgnoreCase(chatGroup.getName()))
                .findFirst();
    }
}
