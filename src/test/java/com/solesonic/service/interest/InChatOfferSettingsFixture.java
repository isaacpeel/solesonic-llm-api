package com.solesonic.service.interest;

import com.solesonic.config.interest.InChatOfferSettings;

import java.time.Duration;

public final class InChatOfferSettingsFixture {
    public static final double DECISION_THRESHOLD = 0.85;
    public static final double MIN_CONFIDENCE = 0.8;
    public static final int MIN_USER_MESSAGES = 2;
    public static final int MIN_WORDS = 4;
    public static final int WINDOW_MESSAGES = 3;
    public static final Duration TTL = Duration.ofHours(72);
    public static final Duration DELIVERY_WAIT = Duration.ofMillis(200);
    public static final int MAX_BACKOFF_DOUBLINGS = 3;

    private InChatOfferSettingsFixture() {
    }

    public static InChatOfferSettings settings() {
        return new InChatOfferSettings(DECISION_THRESHOLD,
                MIN_CONFIDENCE,
                MIN_USER_MESSAGES,
                MIN_WORDS,
                WINDOW_MESSAGES,
                TTL,
                DELIVERY_WAIT,
                MAX_BACKOFF_DOUBLINGS);
    }
}
