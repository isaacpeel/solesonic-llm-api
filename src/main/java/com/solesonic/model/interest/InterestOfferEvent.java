package com.solesonic.model.interest;

import java.util.UUID;

/**
 * The value of the {@code interest_offer} CUSTOM frame a turn ends with when it prompted an offer: just
 * enough for the client to ask "Would you like to be updated about {label}?".
 */
public record InterestOfferEvent(UUID offerId, String label) {
    public static final String NAME = "interest_offer";
}
