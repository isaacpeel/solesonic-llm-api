package com.solesonic.service.interest;

import com.solesonic.config.interest.InChatOfferSettings;
import com.solesonic.model.chat.history.ChatMessage;
import com.solesonic.model.interest.AgentType;
import com.solesonic.model.interest.InChatCandidate;
import com.solesonic.model.interest.InChatCandidates;
import com.solesonic.model.interest.InterestOffer;
import com.solesonic.model.interest.InterestOfferSummary;
import com.solesonic.model.interest.OfferChannel;
import com.solesonic.model.interest.OfferStatus;
import com.solesonic.repository.interest.InterestAgentRepository;
import com.solesonic.repository.interest.InterestOfferRepository;
import com.solesonic.repository.memory.UserMemoryRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InChatInterestOffersTest {
    private static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID CHAT_ID = UUID.randomUUID();

    @Mock
    private InChatEligibility inChatEligibility;

    @Mock
    private InChatInterestDetector inChatInterestDetector;

    @Mock
    private InChatInterestExtractor inChatInterestExtractor;

    @Mock
    private InChatOfferWriter inChatOfferWriter;

    @Mock
    private UserMemoryRepository userMemoryRepository;

    @Mock
    private InterestAgentRepository interestAgentRepository;

    @Mock
    private InterestOfferRepository interestOfferRepository;

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final ChatMessage message = InChatCandidateValidatorTest.message("I follow every Formula 1 race, Ferrari is my team");
    private final InChatTurn turn = new InChatTurn(USER_ID, CHAT_ID, message.getId(), InChatEligibilityTest.searcher());

    @BeforeEach
    void setUp() {
        when(inChatEligibility.check(turn)).thenReturn(new InChatEligibility.Gate(InChatEligibility.Reason.PASSED, List.of(message)));
        when(inChatInterestDetector.probability(USER_ID, List.of(message.getMessage()))).thenReturn(OptionalDouble.of(0.93));
        when(inChatInterestExtractor.extract(eq(USER_ID), anyList(), anyList(), anySet())).thenReturn(new InChatCandidates(List.of(
                new InChatCandidate("sports.formula-1", "Formula 1", "Formula 1 race results", "You follow every race.", 0.9,
                        List.of("I follow every Formula 1 race"), List.of()))));
        when(inChatOfferWriter.write(eq(turn), any())).thenAnswer(invocation -> Optional.of(offer(invocation.getArgument(1))));
        when(interestAgentRepository.findTopicKeys(USER_ID)).thenReturn(List.of("sports.nba"));
        when(interestOfferRepository.findBlockedTopicKeys(eq(USER_ID), any())).thenReturn(List.of());
    }

    @Test
    void aTurnThatShowsALastingInterestIsOfferedIt() {
        Optional<InterestOfferSummary> offered = offers().evaluate(turn);

        assertThat(offered).hasValueSatisfying(summary -> {
            assertThat(summary.label()).isEqualTo("Formula 1");
            assertThat(summary.channel()).isEqualTo(OfferChannel.CHAT);
            assertThat(summary.chatId()).isEqualTo(CHAT_ID);
        });
        assertThat(stage("offered")).isEqualTo(1);
        verify(inChatInterestExtractor).extract(eq(USER_ID), anyList(), anyList(), eq(Set.of("sports.nba")));
    }

    @Test
    void aClosedGateAsksNoModel() {
        when(inChatEligibility.check(turn)).thenReturn(new InChatEligibility.Gate(InChatEligibility.Reason.COOLDOWN, List.of()));

        assertThat(offers().evaluate(turn)).isEmpty();
        verifyNoInteractions(inChatInterestDetector, inChatInterestExtractor, inChatOfferWriter);
        assertThat(stage("gated")).isEqualTo(1);
    }

    @Test
    void aDecisionBelowTheThresholdAsksNoExtraction() {
        when(inChatInterestDetector.probability(any(), anyList())).thenReturn(OptionalDouble.of(0.84));

        assertThat(offers().evaluate(turn)).isEmpty();
        verifyNoInteractions(inChatInterestExtractor, inChatOfferWriter);
        assertThat(stage("kev_no")).isEqualTo(1);
    }

    @Test
    void noDecisionAtAllIsNo() {
        when(inChatInterestDetector.probability(any(), anyList())).thenReturn(OptionalDouble.empty());

        assertThat(offers().evaluate(turn)).isEmpty();
        verifyNoInteractions(inChatInterestExtractor);
    }

    @Test
    void aCandidateWithoutEvidenceIsNeverWritten() {
        when(inChatInterestExtractor.extract(eq(USER_ID), anyList(), anyList(), anySet())).thenReturn(new InChatCandidates(List.of(
                new InChatCandidate("sports.formula-1", "Formula 1", "Formula 1 news", "You follow it.", 0.95,
                        List.of("the user is a big racing fan"), List.of()))));

        assertThat(offers().evaluate(turn)).isEmpty();
        verify(inChatOfferWriter, never()).write(any(), any());
        assertThat(stage("dropped")).isEqualTo(1);
    }

    @Test
    void nothingProposedIsNothingOffered() {
        when(inChatInterestExtractor.extract(eq(USER_ID), anyList(), anyList(), anySet())).thenReturn(new InChatCandidates(List.of()));

        assertThat(offers().evaluate(turn)).isEmpty();
        assertThat(stage("extract_none")).isEqualTo(1);
    }

    @Test
    void anOfferThatLostARaceIsDropped() {
        when(inChatOfferWriter.write(eq(turn), any())).thenThrow(new DataIntegrityViolationException("interest_offer_one_per_chat_idx"));

        assertThat(offers().evaluate(turn)).isEmpty();
        assertThat(stage("conflict")).isEqualTo(1);
    }

    @Test
    void startRunsDetachedAndAFailureIsNoOffer() {
        when(inChatInterestExtractor.extract(eq(USER_ID), anyList(), anyList(), anySet())).thenThrow(new IllegalStateException("model down"));

        assertThat(offers().start(turn).blockOptional(Duration.ofSeconds(5))).isEmpty();
        assertThat(stage("failed")).isEqualTo(1);
    }

    @Test
    void startHandsBackTheOfferWritten() {
        assertThat(offers().start(turn).blockOptional(Duration.ofSeconds(5)))
                .hasValueSatisfying(summary -> assertThat(summary.label()).isEqualTo("Formula 1"));
    }

    private InChatInterestOffers offers() {
        InChatOfferSettings settings = InChatOfferSettingsFixture.settings();

        return new InChatInterestOffers(settings, inChatEligibility, inChatInterestDetector, inChatInterestExtractor,
                new InChatCandidateValidator(settings), inChatOfferWriter, userMemoryRepository, interestAgentRepository,
                interestOfferRepository, InterestSettingsFixture.settings(), meterRegistry, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private double stage(String stage) {
        Counter counter = meterRegistry.find(InChatInterestOffers.STAGE_METRIC).tag("stage", stage).counter();

        return counter == null ? 0 : counter.count();
    }

    private static InterestOffer offer(ValidInChatCandidate candidate) {
        InterestOffer offer = new InterestOffer();
        offer.setId(UUID.randomUUID());
        offer.setUserId(USER_ID);
        offer.setChannel(OfferChannel.CHAT);
        offer.setChatId(CHAT_ID);
        offer.setAgentType(AgentType.NEWS);
        offer.setTopicKey(candidate.topicKey());
        offer.setLabel(candidate.label());
        offer.setRationale(candidate.rationale());
        offer.setStatus(OfferStatus.PENDING);
        offer.setCreated(ZonedDateTime.now());
        offer.setExpires(ZonedDateTime.now().plusDays(3));
        return offer;
    }
}
