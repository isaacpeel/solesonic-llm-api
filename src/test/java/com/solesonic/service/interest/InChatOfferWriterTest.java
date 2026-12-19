package com.solesonic.service.interest;

import com.solesonic.model.interest.InterestOffer;
import com.solesonic.model.interest.InterestScan;
import com.solesonic.model.interest.OfferChannel;
import com.solesonic.model.interest.OfferStatus;
import com.solesonic.model.interest.ScanStatus;
import com.solesonic.repository.interest.InterestAgentRepository;
import com.solesonic.repository.interest.InterestOfferRepository;
import com.solesonic.repository.interest.InterestScanRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InChatOfferWriterTest {
    private static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");
    private static final ZonedDateTime NOW_ZONED = NOW.atZone(ZoneOffset.UTC);
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID CHAT_ID = UUID.randomUUID();
    private static final UUID MESSAGE_ID = UUID.randomUUID();
    private static final ValidInChatCandidate CANDIDATE = new ValidInChatCandidate("sports.formula-1", "Formula 1",
            "Formula 1 race results", "You follow every race.", 0.9, List.of(MESSAGE_ID), List.of());

    @Mock
    private InterestScanRepository interestScanRepository;

    @Mock
    private InterestOfferRepository interestOfferRepository;

    @Mock
    private InterestAgentRepository interestAgentRepository;

    private InChatOfferWriter writer;
    private InterestScan interestScan;
    private final InChatTurn turn = new InChatTurn(USER_ID, CHAT_ID, MESSAGE_ID, null);

    @BeforeEach
    void setUp() {
        OfferBackoff offerBackoff = new OfferBackoff(interestOfferRepository, InterestSettingsFixture.settings(),
                InChatOfferSettingsFixture.settings());

        writer = new InChatOfferWriter(interestScanRepository, interestOfferRepository, interestAgentRepository, offerBackoff,
                InterestSettingsFixture.settings(), InChatOfferSettingsFixture.settings(), Clock.fixed(NOW, ZoneOffset.UTC));

        interestScan = new InterestScan();
        interestScan.setUserId(USER_ID);
        interestScan.setStatus(ScanStatus.IN_PROGRESS);
        interestScan.setUpdated(NOW_ZONED.minusHours(1));

        when(interestScanRepository.lockByUserId(USER_ID)).thenReturn(Optional.of(interestScan));
        when(interestOfferRepository.findBlockedTopicKeys(eq(USER_ID), any())).thenReturn(List.of());
        when(interestOfferRepository.findByUserIdAndStatusInAndDecidedIsNotNullOrderByDecidedDesc(eq(USER_ID), anyCollection(), any()))
                .thenReturn(List.of());
        when(interestOfferRepository.saveAndFlush(any(InterestOffer.class))).thenAnswer(invocation -> {
            InterestOffer offer = invocation.getArgument(0);
            offer.setId(UUID.randomUUID());
            return offer;
        });
    }

    @Test
    void writesAChatOfferUnderTheUsersLockAndRecordsWhenTheyWereAsked() {
        Optional<InterestOffer> written = writer.write(turn, CANDIDATE);

        InOrder order = inOrder(interestScanRepository, interestOfferRepository);
        order.verify(interestScanRepository).insertIfMissing(USER_ID);
        order.verify(interestScanRepository).lockByUserId(USER_ID);
        order.verify(interestOfferRepository).saveAndFlush(any(InterestOffer.class));

        ArgumentCaptor<InterestOffer> captured = ArgumentCaptor.forClass(InterestOffer.class);
        verify(interestOfferRepository).saveAndFlush(captured.capture());
        InterestOffer offer = captured.getValue();

        assertThat(written).contains(offer);
        assertThat(offer.getChannel()).isEqualTo(OfferChannel.CHAT);
        assertThat(offer.getChatId()).isEqualTo(CHAT_ID);
        assertThat(offer.getSourceMessageIds()).containsExactly(MESSAGE_ID);
        assertThat(offer.getSourceMemoryIds()).isEmpty();
        assertThat(offer.getStatus()).isEqualTo(OfferStatus.PENDING);
        assertThat(offer.getExpires()).isEqualTo(NOW_ZONED.plus(InChatOfferSettingsFixture.TTL));

        assertThat(interestScan.getLastOffered()).isEqualTo(NOW_ZONED);
        assertThat(interestScan.getStatus()).isEqualTo(ScanStatus.IN_PROGRESS);
        assertThat(interestScan.getUpdated()).isEqualTo(NOW_ZONED.minusHours(1));
    }

    @Test
    void aChatAlreadyAskedIsNotAskedAgain() {
        when(interestOfferRepository.existsByChatIdAndUserId(CHAT_ID, USER_ID)).thenReturn(true);

        assertRefused();
    }

    @Test
    void anOfferMadeMeanwhileByDiscoveryWins() {
        when(interestOfferRepository.existsByUserIdAndStatus(USER_ID, OfferStatus.PENDING)).thenReturn(true);

        assertRefused();
    }

    @Test
    void anOfferMadeMeanwhileWithinTheCooldownWins() {
        interestScan.setLastOffered(NOW_ZONED.minusMinutes(2));

        assertRefused();
    }

    @Test
    void aTopicTheUserAlreadyFollowsIsNotOffered() {
        when(interestAgentRepository.existsByUserIdAndTopicKey(USER_ID, "sports.formula-1")).thenReturn(true);

        assertRefused();
    }

    @Test
    void aTopicDeclinedRecentlyIsNotOffered() {
        when(interestOfferRepository.findBlockedTopicKeys(eq(USER_ID), eq(NOW_ZONED.minusDays(90)))).thenReturn(List.of("sports.formula-1"));

        assertRefused();
    }

    private void assertRefused() {
        assertThat(writer.write(turn, CANDIDATE)).isEmpty();
        verify(interestOfferRepository, never()).saveAndFlush(any());
        assertThat(interestScan.getLastOffered()).isNotEqualTo(NOW_ZONED);
    }
}
