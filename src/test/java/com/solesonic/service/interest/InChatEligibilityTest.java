package com.solesonic.service.interest;

import com.solesonic.model.chat.history.Chat;
import com.solesonic.model.chat.history.ChatMessage;
import com.solesonic.model.interest.OfferStatus;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.user.UserPreferences;
import com.solesonic.repository.UserPreferencesRepository;
import com.solesonic.repository.agentupdate.AgentUpdateRepository;
import com.solesonic.repository.chat.ChatMessageRepository;
import com.solesonic.repository.chat.ChatRepository;
import com.solesonic.repository.interest.InterestAgentRepository;
import com.solesonic.repository.interest.InterestOfferRepository;
import com.solesonic.repository.interest.InterestScanRepository;
import com.solesonic.repository.interest.InterestUpdateRepository;
import com.solesonic.service.llm.UserLlmKeyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InChatEligibilityTest {
    private static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID CHAT_ID = UUID.randomUUID();

    @Mock
    private UserPreferencesRepository userPreferencesRepository;

    @Mock
    private InterestOfferRepository interestOfferRepository;

    @Mock
    private InterestScanRepository interestScanRepository;

    @Mock
    private InterestAgentRepository interestAgentRepository;

    @Mock
    private InterestUpdateRepository interestUpdateRepository;

    @Mock
    private AgentUpdateRepository agentUpdateRepository;

    @Mock
    private ChatRepository chatRepository;

    @Mock
    private ChatMessageRepository chatMessageRepository;

    @Mock
    private UserLlmKeyService userLlmKeyService;

    private InChatEligibility inChatEligibility;

    private final ChatMessage older = InChatCandidateValidatorTest.message("What time is qualifying on Saturday?");
    private final ChatMessage current = InChatCandidateValidatorTest.message("I follow every Formula 1 race, honestly.");

    @BeforeEach
    void setUp() {
        OfferBackoff offerBackoff = new OfferBackoff(interestOfferRepository, InterestSettingsFixture.settings(),
                InChatOfferSettingsFixture.settings());

        inChatEligibility = new InChatEligibility(userPreferencesRepository, interestOfferRepository, interestScanRepository,
                interestAgentRepository, interestUpdateRepository, agentUpdateRepository, chatRepository, chatMessageRepository,
                userLlmKeyService, offerBackoff, InterestSettingsFixture.settings(), InChatOfferSettingsFixture.settings(),
                Clock.fixed(NOW, ZoneOffset.UTC));

        when(userPreferencesRepository.findByUserId(USER_ID)).thenReturn(Optional.empty());
        when(interestScanRepository.findLastOffered(USER_ID)).thenReturn(Optional.empty());
        when(interestOfferRepository.findByUserIdAndStatusInAndDecidedIsNotNullOrderByDecidedDesc(eq(USER_ID), anyCollection(), any()))
                .thenReturn(List.of());
        when(userLlmKeyService.findKey(USER_ID)).thenReturn(Optional.of(new LlmApiKey("sk-test")));
        when(chatRepository.findByIdAndUserId(CHAT_ID, USER_ID)).thenReturn(Optional.of(new Chat()));
        when(chatMessageRepository.countByChatIdAndMessageType(CHAT_ID, MessageType.USER)).thenReturn(2L);
        when(chatMessageRepository.findByChatIdAndMessageTypeOrderByTimestampDesc(eq(CHAT_ID), eq(MessageType.USER), any()))
                .thenReturn(List.of(current, older));
    }

    @Test
    void anOrdinaryTurnPassesWithItsWindowOldestFirst() {
        InChatEligibility.Gate gate = inChatEligibility.check(turn(current.getId(), searcher()));

        assertThat(gate.passed()).isTrue();
        assertThat(gate.window()).containsExactly(older, current);
    }

    @Test
    void aUserWhoTurnedSuggestionsOffIsNeverReadFurther() {
        UserPreferences preferences = new UserPreferences();
        preferences.setInterestSuggestionsInChat(false);
        when(userPreferencesRepository.findByUserId(USER_ID)).thenReturn(Optional.of(preferences));

        assertThat(reason()).isEqualTo(InChatEligibility.Reason.SUGGESTIONS_OFF);
        verifyNoInteractions(chatMessageRepository);
    }

    @Test
    void aChatIsAskedOnce() {
        when(interestOfferRepository.existsByChatIdAndUserId(CHAT_ID, USER_ID)).thenReturn(true);

        assertThat(reason()).isEqualTo(InChatEligibility.Reason.CHAT_ALREADY_ASKED);
    }

    @Test
    void oneQuestionIsOpenAtATime() {
        when(interestOfferRepository.existsByUserIdAndStatus(USER_ID, OfferStatus.PENDING)).thenReturn(true);

        assertThat(reason()).isEqualTo(InChatEligibility.Reason.OFFER_PENDING);
    }

    @Test
    void aUserOfferedSomethingThisWeekIsNotAskedAgain() {
        when(interestScanRepository.findLastOffered(USER_ID)).thenReturn(Optional.of(NOW.atZone(ZoneOffset.UTC).minusDays(3)));

        assertThat(reason()).isEqualTo(InChatEligibility.Reason.COOLDOWN);
    }

    @Test
    void aUserWhoCannotSearchTheWebIsNotAsked() {
        InChatEligibility.Gate gate = inChatEligibility.check(turn(current.getId(), new TestingAuthenticationToken("user", null)));

        assertThat(gate.reason()).isEqualTo(InChatEligibility.Reason.NOT_PERMITTED);
    }

    @Test
    void aUserAtTheAgentLimitIsNotAsked() {
        when(interestAgentRepository.countByUserId(USER_ID)).thenReturn((long) InterestSettingsFixture.MAX_AGENTS_PER_USER);

        assertThat(reason()).isEqualTo(InChatEligibility.Reason.AGENT_LIMIT);
    }

    @Test
    void aUserWithoutAModelKeyIsNotRead() {
        when(userLlmKeyService.findKey(USER_ID)).thenReturn(Optional.empty());

        assertThat(reason()).isEqualTo(InChatEligibility.Reason.NO_MODEL_KEY);
    }

    @Test
    void aChatThatIsNotTheUsersOwnConversationIsNotRead() {
        when(chatRepository.findByIdAndUserId(CHAT_ID, USER_ID)).thenReturn(Optional.empty());

        assertThat(reason()).isEqualTo(InChatEligibility.Reason.NOT_A_CONVERSATION);
    }

    @Test
    void newsAndAgentUpdateChatsAreNotRead() {
        when(interestUpdateRepository.existsByChatIdAndUserId(CHAT_ID, USER_ID)).thenReturn(true);
        assertThat(reason()).isEqualTo(InChatEligibility.Reason.NEWS_CHAT);

        when(interestUpdateRepository.existsByChatIdAndUserId(CHAT_ID, USER_ID)).thenReturn(false);
        when(agentUpdateRepository.existsByChatIdAndUserId(CHAT_ID, USER_ID)).thenReturn(true);
        assertThat(reason()).isEqualTo(InChatEligibility.Reason.AGENT_UPDATE_CHAT);
    }

    @Test
    void aConversationsFirstMessageIsNotRead() {
        when(chatMessageRepository.countByChatIdAndMessageType(CHAT_ID, MessageType.USER)).thenReturn(1L);

        assertThat(reason()).isEqualTo(InChatEligibility.Reason.TOO_FEW_MESSAGES);
    }

    @Test
    void aShortFollowUpIsNotRead() {
        ChatMessage thanks = InChatCandidateValidatorTest.message("thanks, that helps");
        when(chatMessageRepository.findByChatIdAndMessageTypeOrderByTimestampDesc(eq(CHAT_ID), eq(MessageType.USER), any()))
                .thenReturn(List.of(thanks, older));

        assertThat(inChatEligibility.check(turn(thanks.getId(), searcher())).reason()).isEqualTo(InChatEligibility.Reason.MESSAGE_TOO_SHORT);
    }

    @Test
    void aTurnWhoseMessageIsNoLongerInTheWindowIsNotRead() {
        assertThat(inChatEligibility.check(turn(UUID.randomUUID(), searcher())).reason())
                .isEqualTo(InChatEligibility.Reason.MESSAGE_TOO_SHORT);
    }

    @Test
    void wordsAreCountedOnWhitespace() {
        assertThat(InChatEligibility.words("  I follow   Formula 1 ")).isEqualTo(4);
        assertThat(InChatEligibility.words(null)).isZero();
        assertThat(InChatEligibility.words("   ")).isZero();
    }

    private InChatEligibility.Reason reason() {
        return inChatEligibility.check(turn(current.getId(), searcher())).reason();
    }

    private static InChatTurn turn(UUID userMessageId, Authentication authentication) {
        return new InChatTurn(USER_ID, CHAT_ID, userMessageId, authentication);
    }

    static Authentication searcher() {
        return new TestingAuthenticationToken("user", null, InterestOfferService.WEB_SEARCH_AUTHORITY);
    }
}
