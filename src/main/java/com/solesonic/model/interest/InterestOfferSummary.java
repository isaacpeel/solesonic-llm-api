package com.solesonic.model.interest;

import java.time.ZonedDateTime;
import java.util.UUID;

/**
 * What a client is told about an offer. The query, the topic key and the memories and messages it came
 * from are deliberately absent: the user sees what would be watched and why, nothing about how it was
 * found. {@code chatId} is the user's own conversation the offer was made in, null for discovery.
 */
public record InterestOfferSummary(UUID id,
                                   OfferChannel channel,
                                   UUID chatId,
                                   AgentType agentType,
                                   String label,
                                   String rationale,
                                   OfferStatus status,
                                   ZonedDateTime created,
                                   ZonedDateTime expires) {

    public static InterestOfferSummary of(InterestOffer interestOffer) {
        return new InterestOfferSummary(interestOffer.getId(),
                interestOffer.getChannel(),
                interestOffer.getChatId(),
                interestOffer.getAgentType(),
                interestOffer.getLabel(),
                interestOffer.getRationale(),
                interestOffer.getStatus(),
                interestOffer.getCreated(),
                interestOffer.getExpires());
    }
}
