package com.solesonic.service.interest;

import com.solesonic.config.interest.InChatOfferSettings;
import com.solesonic.config.interest.InterestSettings;
import com.solesonic.model.chat.history.ChatMessage;
import com.solesonic.model.interest.InChatCandidates;
import com.solesonic.model.interest.InterestOffer;
import com.solesonic.model.interest.InterestOfferSummary;
import com.solesonic.model.memory.MemoryKind;
import com.solesonic.model.memory.MemoryStatus;
import com.solesonic.model.memory.UserMemory;
import com.solesonic.repository.interest.InterestAgentRepository;
import com.solesonic.repository.interest.InterestOfferRepository;
import com.solesonic.repository.memory.UserMemoryRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Offers a news agent during a conversation, when what the user says in it shows a lasting interest
 * (~/plans/solesonic-llm-api/in-chat-interest-offers). A funnel, each stage far rarer than the one before:
 * <ol>
 *     <li>{@link InChatEligibility}: indexed lookups only, every limit on how often anyone is asked;</li>
 *     <li>{@link InChatInterestDetector}: one yes/no question to the decision model;</li>
 *     <li>{@link InChatInterestExtractor} and {@link InChatCandidateValidator}: one topic, backed by the
 *     user's own words;</li>
 *     <li>{@link InChatOfferWriter}: every limit again, under lock.</li>
 * </ol>
 * It runs beside the reply from the moment the turn starts, since all its evidence is the user's messages,
 * and never delays or fails the turn: any failure is no offer.
 */
@Service
public class InChatInterestOffers {
    private static final Logger log = LoggerFactory.getLogger(InChatInterestOffers.class);

    static final String STAGE_METRIC = "interest.offer.in_chat";

    private static final Set<MemoryKind> SHOWN_KINDS = Set.of(MemoryKind.FACT, MemoryKind.PREFERENCE);

    enum Stage {
        GATED,
        KEV_NO,
        EXTRACT_NONE,
        DROPPED,
        REFUSED,
        CONFLICT,
        OFFERED,
        FAILED
    }

    private final InChatOfferSettings inChatOfferSettings;
    private final InChatEligibility inChatEligibility;
    private final InChatInterestDetector inChatInterestDetector;
    private final InChatInterestExtractor inChatInterestExtractor;
    private final InChatCandidateValidator inChatCandidateValidator;
    private final InChatOfferWriter inChatOfferWriter;
    private final UserMemoryRepository userMemoryRepository;
    private final InterestAgentRepository interestAgentRepository;
    private final InterestOfferRepository interestOfferRepository;
    private final InterestSettings interestSettings;
    private final MeterRegistry meterRegistry;
    private final Clock clock;

    public InChatInterestOffers(InChatOfferSettings inChatOfferSettings,
                                InChatEligibility inChatEligibility,
                                InChatInterestDetector inChatInterestDetector,
                                InChatInterestExtractor inChatInterestExtractor,
                                InChatCandidateValidator inChatCandidateValidator,
                                InChatOfferWriter inChatOfferWriter,
                                UserMemoryRepository userMemoryRepository,
                                InterestAgentRepository interestAgentRepository,
                                InterestOfferRepository interestOfferRepository,
                                InterestSettings interestSettings,
                                MeterRegistry meterRegistry,
                                Clock clock) {
        this.inChatOfferSettings = inChatOfferSettings;
        this.inChatEligibility = inChatEligibility;
        this.inChatInterestDetector = inChatInterestDetector;
        this.inChatInterestExtractor = inChatInterestExtractor;
        this.inChatCandidateValidator = inChatCandidateValidator;
        this.inChatOfferWriter = inChatOfferWriter;
        this.userMemoryRepository = userMemoryRepository;
        this.interestAgentRepository = interestAgentRepository;
        this.interestOfferRepository = interestOfferRepository;
        this.interestSettings = interestSettings;
        this.meterRegistry = meterRegistry;
        this.clock = clock;
    }

    /**
     * Starts reading the turn now, detached from any subscriber, and returns its result: the offer written,
     * or empty. Waiting on the result with a timeout does not stop the reading, so an offer that comes too
     * late for the turn's end is still written, and the client finds it by chat.
     */
    public Mono<InterestOfferSummary> start(InChatTurn turn) {
        Mono<InterestOfferSummary> evaluation = Mono.fromCallable(() -> evaluate(turn).orElse(null))
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorResume(exception -> {
                    count(Stage.FAILED);
                    log.warn("In-chat interest offer failed for chat {} of user {} ({})", turn.chatId(), turn.userId(),
                            exception.getClass().getSimpleName());
                    log.debug("In-chat interest offer failure for chat {}", turn.chatId(), exception);

                    return Mono.empty();
                })
                .cache();

        evaluation.subscribe(ignored -> {
        }, ignored -> {
        });

        return evaluation;
    }

    Optional<InterestOfferSummary> evaluate(InChatTurn turn) {
        InChatEligibility.Gate gate = inChatEligibility.check(turn);

        if (!gate.passed()) {
            count(Stage.GATED);
            log.debug("Chat {} not read for an interest: {}", turn.chatId(), gate.reason());

            return Optional.empty();
        }

        List<String> messages = gate.window().stream().map(ChatMessage::getMessage).toList();
        OptionalDouble probability = inChatInterestDetector.probability(turn.userId(), messages);

        if (probability.isEmpty() || probability.getAsDouble() < inChatOfferSettings.decisionThreshold()) {
            count(Stage.KEV_NO);

            return Optional.empty();
        }

        List<UserMemory> memories = memories(turn.userId());
        Set<String> blocked = blocked(turn.userId());
        InChatCandidates candidates = inChatInterestExtractor.extract(turn.userId(), messages, memories, blocked);
        InChatCandidateValidator.Outcome outcome = inChatCandidateValidator.validate(candidates, gate.window(), memories, blocked);

        if (outcome.candidate().isEmpty()) {
            count(outcome.drops().isEmpty() ? Stage.EXTRACT_NONE : Stage.DROPPED);
            log.info("Chat {} of user {} read for an interest at {}: nothing offered (dropped {})", turn.chatId(), turn.userId(),
                    String.format("%.2f", probability.getAsDouble()), outcome.drops());

            return Optional.empty();
        }

        ValidInChatCandidate candidate = outcome.candidate().get();

        Optional<InterestOffer> written;

        try {
            written = inChatOfferWriter.write(turn, candidate);
        } catch (DataIntegrityViolationException exception) {
            count(Stage.CONFLICT);
            log.info("In-chat offer for chat {} of user {} lost a race to another offer", turn.chatId(), turn.userId());

            return Optional.empty();
        }

        if (written.isEmpty()) {
            count(Stage.REFUSED);

            return Optional.empty();
        }

        count(Stage.OFFERED);
        log.info("Offered {} ({}, confidence {}) in chat {} of user {}: offer {}", candidate.label(), candidate.topicKey(),
                String.format("%.2f", candidate.confidence()), turn.chatId(), turn.userId(), written.get().getId());

        return written.map(InterestOfferSummary::of);
    }

    /**
     * The owner's own active facts and preferences, the same set discovery reads, as corroboration.
     */
    private List<UserMemory> memories(UUID userId) {
        return userMemoryRepository.findByUserIdAndStatusInOrderByCreatedAsc(userId, Set.of(MemoryStatus.ACTIVE))
                .stream()
                .filter(memory -> userId.equals(memory.getUserId()))
                .filter(memory -> memory.getStatus() == MemoryStatus.ACTIVE)
                .filter(memory -> SHOWN_KINDS.contains(memory.getKind()))
                .toList();
    }

    private Set<String> blocked(UUID userId) {
        Set<String> blocked = new TreeSet<>(interestAgentRepository.findTopicKeys(userId));
        ZonedDateTime declinedAfter = ZonedDateTime.now(clock).minus(interestSettings.declineCooldown());

        blocked.addAll(interestOfferRepository.findBlockedTopicKeys(userId, declinedAfter));

        return blocked;
    }

    private void count(Stage stage) {
        Counter.builder(STAGE_METRIC)
                .description("In-chat interest offer funnel: where each read turn stopped")
                .tag("stage", stage.name().toLowerCase(Locale.ROOT))
                .register(meterRegistry)
                .increment();
    }
}
