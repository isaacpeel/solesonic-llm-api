package com.solesonic.service.interest;

import com.solesonic.config.interest.InChatOfferSettings;
import com.solesonic.config.interest.InterestSettings;
import com.solesonic.model.chat.history.ChatMessage;
import com.solesonic.model.interest.OfferStatus;
import com.solesonic.model.user.UserPreferences;
import com.solesonic.repository.agentupdate.AgentUpdateRepository;
import com.solesonic.repository.chat.ChatMessageRepository;
import com.solesonic.repository.chat.ChatRepository;
import com.solesonic.repository.interest.InterestAgentRepository;
import com.solesonic.repository.interest.InterestOfferRepository;
import com.solesonic.repository.interest.InterestScanRepository;
import com.solesonic.repository.interest.InterestUpdateRepository;
import com.solesonic.repository.UserPreferencesRepository;
import com.solesonic.service.llm.UserLlmKeyService;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.data.domain.Limit;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Stage 0 of the in-chat offer funnel: whether this turn may be read for an interest at all, decided
 * without any model call. Every check fails closed and the cheapest come first, so for almost every turn
 * this is the whole cost: a handful of indexed lookups, off the reply's path.
 */
@Service
public class InChatEligibility {
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    public enum Reason {
        PASSED,
        SUGGESTIONS_OFF,
        CHAT_ALREADY_ASKED,
        OFFER_PENDING,
        COOLDOWN,
        NOT_PERMITTED,
        AGENT_LIMIT,
        NO_MODEL_KEY,
        NOT_A_CONVERSATION,
        NEWS_CHAT,
        AGENT_UPDATE_CHAT,
        TOO_FEW_MESSAGES,
        MESSAGE_TOO_SHORT
    }

    /**
     * @param window the most recent user messages, oldest first, this turn's last; empty unless passed
     */
    public record Gate(Reason reason, List<ChatMessage> window) {
        static Gate closed(Reason reason) {
            return new Gate(reason, List.of());
        }

        public boolean passed() {
            return reason == Reason.PASSED;
        }
    }

    private final UserPreferencesRepository userPreferencesRepository;
    private final InterestOfferRepository interestOfferRepository;
    private final InterestScanRepository interestScanRepository;
    private final InterestAgentRepository interestAgentRepository;
    private final InterestUpdateRepository interestUpdateRepository;
    private final AgentUpdateRepository agentUpdateRepository;
    private final ChatRepository chatRepository;
    private final ChatMessageRepository chatMessageRepository;
    private final UserLlmKeyService userLlmKeyService;
    private final OfferBackoff offerBackoff;
    private final InterestSettings interestSettings;
    private final InChatOfferSettings inChatOfferSettings;
    private final Clock clock;

    public InChatEligibility(UserPreferencesRepository userPreferencesRepository,
                             InterestOfferRepository interestOfferRepository,
                             InterestScanRepository interestScanRepository,
                             InterestAgentRepository interestAgentRepository,
                             InterestUpdateRepository interestUpdateRepository,
                             AgentUpdateRepository agentUpdateRepository,
                             ChatRepository chatRepository,
                             ChatMessageRepository chatMessageRepository,
                             UserLlmKeyService userLlmKeyService,
                             OfferBackoff offerBackoff,
                             InterestSettings interestSettings,
                             InChatOfferSettings inChatOfferSettings,
                             Clock clock) {
        this.userPreferencesRepository = userPreferencesRepository;
        this.interestOfferRepository = interestOfferRepository;
        this.interestScanRepository = interestScanRepository;
        this.interestAgentRepository = interestAgentRepository;
        this.interestUpdateRepository = interestUpdateRepository;
        this.agentUpdateRepository = agentUpdateRepository;
        this.chatRepository = chatRepository;
        this.chatMessageRepository = chatMessageRepository;
        this.userLlmKeyService = userLlmKeyService;
        this.offerBackoff = offerBackoff;
        this.interestSettings = interestSettings;
        this.inChatOfferSettings = inChatOfferSettings;
        this.clock = clock;
    }

    public Gate check(InChatTurn turn) {
        if (!suggestionsOn(turn)) {
            return Gate.closed(Reason.SUGGESTIONS_OFF);
        }

        if (interestOfferRepository.existsByChatIdAndUserId(turn.chatId(), turn.userId())) {
            return Gate.closed(Reason.CHAT_ALREADY_ASKED);
        }

        if (interestOfferRepository.existsByUserIdAndStatus(turn.userId(), OfferStatus.PENDING)) {
            return Gate.closed(Reason.OFFER_PENDING);
        }

        ZonedDateTime lastOffered = interestScanRepository.findLastOffered(turn.userId()).orElse(null);

        if (!offerBackoff.allows(turn.userId(), lastOffered, ZonedDateTime.now(clock))) {
            return Gate.closed(Reason.COOLDOWN);
        }

        if (!hasAuthority(turn.authentication(), InterestOfferService.WEB_SEARCH_AUTHORITY)) {
            return Gate.closed(Reason.NOT_PERMITTED);
        }

        if (interestAgentRepository.countByUserId(turn.userId()) >= interestSettings.maxAgentsPerUser()) {
            return Gate.closed(Reason.AGENT_LIMIT);
        }

        if (userLlmKeyService.findKey(turn.userId()).isEmpty()) {
            return Gate.closed(Reason.NO_MODEL_KEY);
        }

        if (chatRepository.findByIdAndUserId(turn.chatId(), turn.userId()).isEmpty()) {
            return Gate.closed(Reason.NOT_A_CONVERSATION);
        }

        if (interestUpdateRepository.existsByChatIdAndUserId(turn.chatId(), turn.userId())) {
            return Gate.closed(Reason.NEWS_CHAT);
        }

        if (agentUpdateRepository.existsByChatIdAndUserId(turn.chatId(), turn.userId())) {
            return Gate.closed(Reason.AGENT_UPDATE_CHAT);
        }

        if (chatMessageRepository.countByChatIdAndMessageType(turn.chatId(), MessageType.USER) < inChatOfferSettings.minUserMessages()) {
            return Gate.closed(Reason.TOO_FEW_MESSAGES);
        }

        List<ChatMessage> window = window(turn);

        ChatMessage current = window.stream()
                .filter(message -> Objects.equals(message.getId(), turn.userMessageId()))
                .findFirst()
                .orElse(null);

        if (current == null || words(current.getMessage()) < inChatOfferSettings.minWords()) {
            return Gate.closed(Reason.MESSAGE_TOO_SHORT);
        }

        return new Gate(Reason.PASSED, window);
    }

    private boolean suggestionsOn(InChatTurn turn) {
        return userPreferencesRepository.findByUserId(turn.userId())
                .map(UserPreferences::getInterestSuggestionsInChat)
                .orElse(Boolean.TRUE)
                .booleanValue();
    }

    private List<ChatMessage> window(InChatTurn turn) {
        List<ChatMessage> newestFirst = chatMessageRepository.findByChatIdAndMessageTypeOrderByTimestampDesc(turn.chatId(),
                MessageType.USER, Limit.of(inChatOfferSettings.windowMessages()));

        List<ChatMessage> oldestFirst = new ArrayList<>(newestFirst);
        Collections.reverse(oldestFirst);

        return List.copyOf(oldestFirst);
    }

    static int words(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }

        return WHITESPACE.split(text.trim()).length;
    }

    static boolean hasAuthority(Authentication authentication, String authority) {
        return authentication != null && authentication.getAuthorities()
                .stream()
                .anyMatch(grantedAuthority -> authority.equals(grantedAuthority.getAuthority()));
    }
}
