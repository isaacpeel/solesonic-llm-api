package com.solesonic.service.chat;

import com.solesonic.model.chat.ActivitySnapshot;
import com.solesonic.model.chat.RecipeCatalogRequest;
import com.solesonic.model.chat.group.ChatGroup;
import com.solesonic.model.chat.history.Chat;
import com.solesonic.model.chat.history.ChatMessage;
import com.solesonic.repository.chat.ChatMessageRepository;
import com.solesonic.repository.chat.ChatRepository;
import com.solesonic.service.interest.InterestChatWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RecipeCatalogServiceTest {
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID CHAT_ID = UUID.randomUUID();
    private static final UUID GROUP_ID = UUID.randomUUID();
    private static final ActivitySnapshot RECIPE = new ActivitySnapshot("card-1", "recipe", Map.of("title", "Soup"));
    private static final ActivitySnapshot PLACES = new ActivitySnapshot("card-2", "places", Map.of("title", "Ramen"));

    @Mock
    private ChatService chatService;
    @Mock
    private ChatGroupService chatGroupService;
    @Mock
    private ChatRepository chatRepository;
    @Mock
    private ChatMessageRepository chatMessageRepository;
    @Mock
    private InterestChatWriter chatWriter;
    @InjectMocks
    private RecipeCatalogService recipeCatalogService;

    private static ChatGroup group(String name) {
        ChatGroup chatGroup = new ChatGroup();
        chatGroup.setId(GROUP_ID);
        chatGroup.setUserId(USER_ID);
        chatGroup.setName(name);

        return chatGroup;
    }

    private void givenTheChat() {
        ChatMessage cards = new ChatMessage();
        cards.setActivities(List.of(PLACES, RECIPE));
        when(chatService.requireOwned(CHAT_ID)).thenReturn(USER_ID);
        when(chatMessageRepository.findByChatId(CHAT_ID)).thenReturn(List.of(new ChatMessage(), cards));
    }

    private void givenTheChatIsWritten() {
        when(chatWriter.write(any(), anyString(), any(), anyString(), any(), any())).thenReturn(new Chat());
    }

    private static RecipeCatalogRequest request(String cardId) {
        return new RecipeCatalogRequest(CHAT_ID, cardId);
    }

    @Test
    void createsTheRecipeGroupForAUserWithoutOne() {
        givenTheChat();
        givenTheChatIsWritten();
        when(chatGroupService.get()).thenReturn(List.of(group("Work")));
        when(chatGroupService.create("Recipes")).thenReturn(group("Recipes"));

        recipeCatalogService.add(request("card-1"));

        verify(chatWriter).write(eq(USER_ID), eq("Soup"), eq(GROUP_ID), eq(RecipeCatalogService.MESSAGE), eq(List.of(RECIPE)), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"Recipes", "recipes", "Recipe"})
    void usesTheRecipeGroupTheUserHas(String name) {
        givenTheChat();
        givenTheChatIsWritten();
        when(chatGroupService.get()).thenReturn(List.of(group(name)));

        recipeCatalogService.add(request("card-1"));

        verify(chatGroupService, never()).create(anyString());
        verify(chatWriter).write(eq(USER_ID), eq("Soup"), eq(GROUP_ID), anyString(), eq(List.of(RECIPE)), any());
    }

    @Test
    void addsACardOnlyOnce() {
        givenTheChat();
        when(chatGroupService.get()).thenReturn(List.of(group("Recipes")));
        when(chatRepository.existsCardInGroup(USER_ID, GROUP_ID, "card-1")).thenReturn(true);

        recipeCatalogService.add(request("card-1"));

        verifyNoInteractions(chatWriter);
    }

    @Test
    void listsTheCardsInTheRecipeGroup() {
        when(chatGroupService.get()).thenReturn(List.of(group("Recipes")));
        when(chatRepository.findCardIdsInGroup(USER_ID, GROUP_ID, "recipe")).thenReturn(List.of("card-1"));

        assertThat(recipeCatalogService.cardIds()).containsExactly("card-1");
    }

    @Test
    void listsNothingAndCreatesNoGroupForAUserWithoutOne() {
        when(chatGroupService.get()).thenReturn(List.of(group("Work")));

        assertThat(recipeCatalogService.cardIds()).isEmpty();
        verify(chatGroupService, never()).create(anyString());
        verifyNoInteractions(chatRepository);
    }

    @ParameterizedTest
    @ValueSource(strings = {"card-2", "card-3"})
    void refusesACardThatIsNotARecipeInTheChat(String cardId) {
        givenTheChat();

        assertThatThrownBy(() -> recipeCatalogService.add(request(cardId)))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        verifyNoInteractions(chatGroupService, chatWriter);
    }

    @Test
    void refusesAChatThatIsNotTheCallers() {
        when(chatService.requireOwned(CHAT_ID)).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> recipeCatalogService.add(request("card-1"))).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(chatMessageRepository, chatGroupService, chatWriter);
    }
}
