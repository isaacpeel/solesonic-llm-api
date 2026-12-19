package com.solesonic.config.interest;

import java.time.Duration;

/**
 * In-chat offer configuration, validated once at startup by {@link InterestConfig}. Kept apart from
 * {@link InterestSettings}, which background discovery and the news agents share.
 *
 * @param decisionThreshold    the decision model's probability of a lasting interest at or above which the
 *                             extraction model is asked
 * @param minConfidence        the extraction model's confidence below which a candidate is dropped; stricter
 *                             than discovery's, since the evidence is one conversation
 * @param minUserMessages      user messages the conversation must hold, this turn's included
 * @param minWords             words this turn's message must hold to be read at all
 * @param windowMessages       the most recent user messages both models are shown
 * @param offerTimeToLive      how long an unanswered in-chat offer stays open
 * @param deliveryWait         how long the end of a turn waits for the offer before finishing without it
 * @param maxBackoffDoublings  how many times the offer cooldown doubles after offers that were not accepted
 */
public record InChatOfferSettings(double decisionThreshold,
                                  double minConfidence,
                                  int minUserMessages,
                                  int minWords,
                                  int windowMessages,
                                  Duration offerTimeToLive,
                                  Duration deliveryWait,
                                  int maxBackoffDoublings) {
}
