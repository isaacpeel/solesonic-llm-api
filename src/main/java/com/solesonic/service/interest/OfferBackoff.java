package com.solesonic.service.interest;

import com.solesonic.config.interest.InChatOfferSettings;
import com.solesonic.config.interest.InterestSettings;
import com.solesonic.model.interest.InterestOffer;
import com.solesonic.model.interest.OfferStatus;
import com.solesonic.repository.interest.InterestOfferRepository;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The spacing between two offers to one user, on either channel: the offer cooldown, doubled once for
 * each of the user's most recent answers in a row that was not a yes, up to {@code maxBackoffDoublings}.
 * A single accept resets it. A withdrawn offer was never answered and does not count either way.
 */
@Component
public class OfferBackoff {
    private static final Set<OfferStatus> ANSWERS = EnumSet.of(OfferStatus.ACCEPTED, OfferStatus.DECLINED, OfferStatus.EXPIRED);

    private final InterestOfferRepository interestOfferRepository;
    private final Duration offerCooldown;
    private final int maxBackoffDoublings;

    public OfferBackoff(InterestOfferRepository interestOfferRepository,
                        InterestSettings interestSettings,
                        InChatOfferSettings inChatOfferSettings) {
        this.interestOfferRepository = interestOfferRepository;
        this.offerCooldown = interestSettings.offerCooldown();
        this.maxBackoffDoublings = inChatOfferSettings.maxBackoffDoublings();
    }

    /**
     * Whether a user last offered something at {@code lastOffered} (null for never) may be offered
     * something {@code now}.
     */
    public boolean allows(UUID userId, ZonedDateTime lastOffered, ZonedDateTime now) {
        if (lastOffered == null) {
            return true;
        }

        return !now.isBefore(lastOffered.plus(cooldown(userId)));
    }

    public Duration cooldown(UUID userId) {
        if (maxBackoffDoublings == 0) {
            return offerCooldown;
        }

        List<InterestOffer> recent = interestOfferRepository.findByUserIdAndStatusInAndDecidedIsNotNullOrderByDecidedDesc(userId,
                ANSWERS, Limit.of(maxBackoffDoublings));

        return cooldown(offerCooldown, unansweredInARow(recent));
    }

    static Duration cooldown(Duration offerCooldown, int doublings) {
        return offerCooldown.multipliedBy(1L << doublings);
    }

    static int unansweredInARow(List<InterestOffer> newestFirst) {
        int count = 0;

        for (InterestOffer offer : newestFirst) {
            if (offer.getStatus() == OfferStatus.ACCEPTED) {
                break;
            }

            count++;
        }

        return count;
    }
}
