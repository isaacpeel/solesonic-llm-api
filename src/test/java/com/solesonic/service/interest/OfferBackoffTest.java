package com.solesonic.service.interest;

import com.solesonic.model.interest.InterestOffer;
import com.solesonic.model.interest.OfferStatus;
import com.solesonic.repository.interest.InterestOfferRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Limit;

import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OfferBackoffTest {
    private static final UUID USER_ID = UUID.randomUUID();
    private static final ZonedDateTime NOW = ZonedDateTime.of(2026, 12, 13, 12, 0, 0, 0, ZoneOffset.UTC);

    @Mock
    private InterestOfferRepository interestOfferRepository;

    private OfferBackoff offerBackoff;

    @BeforeEach
    void setUp() {
        offerBackoff = new OfferBackoff(interestOfferRepository, InterestSettingsFixture.settings(), InChatOfferSettingsFixture.settings());
        answers();
    }

    @Test
    void aUserNeverOfferedAnythingMayBeOffered() {
        assertThat(offerBackoff.allows(USER_ID, null, NOW)).isTrue();
    }

    @Test
    void withNoAnswersTheCooldownIsTheBaseOne() {
        assertThat(offerBackoff.cooldown(USER_ID)).isEqualTo(Duration.ofDays(7));
        assertThat(offerBackoff.allows(USER_ID, NOW.minusDays(6), NOW)).isFalse();
        assertThat(offerBackoff.allows(USER_ID, NOW.minusDays(7), NOW)).isTrue();
    }

    @Test
    void eachDeclineOrLapseInARowDoublesTheCooldown() {
        answers(OfferStatus.DECLINED, OfferStatus.EXPIRED);

        assertThat(offerBackoff.cooldown(USER_ID)).isEqualTo(Duration.ofDays(28));
        assertThat(offerBackoff.allows(USER_ID, NOW.minusDays(27), NOW)).isFalse();
    }

    @Test
    void anAcceptResetsTheBackoff() {
        answers(OfferStatus.ACCEPTED, OfferStatus.DECLINED, OfferStatus.DECLINED);

        assertThat(offerBackoff.cooldown(USER_ID)).isEqualTo(Duration.ofDays(7));
    }

    @Test
    void onlyAnswersSinceTheLastAcceptCount() {
        answers(OfferStatus.DECLINED, OfferStatus.ACCEPTED, OfferStatus.DECLINED);

        assertThat(offerBackoff.cooldown(USER_ID)).isEqualTo(Duration.ofDays(14));
    }

    @Test
    void theBackoffIsCappedByReadingNoFurtherBack() {
        answers(OfferStatus.DECLINED, OfferStatus.DECLINED, OfferStatus.DECLINED);

        assertThat(offerBackoff.cooldown(USER_ID)).isEqualTo(Duration.ofDays(56));
        verify(interestOfferRepository).findByUserIdAndStatusInAndDecidedIsNotNullOrderByDecidedDesc(eq(USER_ID), anyCollection(),
                eq(Limit.of(InChatOfferSettingsFixture.MAX_BACKOFF_DOUBLINGS)));
    }

    private void answers(OfferStatus... newestFirst) {
        List<InterestOffer> offers = Arrays.stream(newestFirst).map(status -> {
            InterestOffer offer = new InterestOffer();
            offer.setStatus(status);
            return offer;
        }).toList();

        when(interestOfferRepository.findByUserIdAndStatusInAndDecidedIsNotNullOrderByDecidedDesc(eq(USER_ID), anyCollection(), any()))
                .thenReturn(offers);
    }
}
