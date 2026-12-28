package com.solesonic.service.prompt;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

class UserTimeZoneRuleTest {

    private static final Instant DECEMBER = Instant.parse("2026-12-25T21:00:00Z");
    private static final Instant JULY = Instant.parse("2026-07-01T12:00:00Z");

    @Test
    void winterNamesTheZoneItsOffsetAndTheNextClockChange() {
        assertThat(UserTimeZoneRule.forUser(ZoneId.of("America/Denver"), DECEMBER))
                .startsWith("**Dates and times:** The user's time zone is America/Denver "
                        + "(UTC-07:00 now; UTC-06:00 from March 14, 2027).")
                .contains("Use the offset in force on the date you are showing.")
                .contains("Never shift a date that has no time.")
                .contains("show the time as given.")
                .endsWith("Leave times already in the user's zone as they are. Never talk about the time zone itself or say that times were converted, unless asked: the abbreviation is enough.");
    }

    @Test
    void summerNamesTheAutumnChange() {
        assertThat(UserTimeZoneRule.forUser(ZoneId.of("America/Denver"), JULY))
                .contains("(UTC-06:00 now; UTC-07:00 from November 1, 2026)");
    }

    @Test
    void aSouthernZoneChangesTheOtherWay() {
        assertThat(UserTimeZoneRule.forUser(ZoneId.of("Australia/Sydney"), DECEMBER))
                .contains("(UTC+11:00 now; UTC+10:00 from April 4, 2027)");
    }

    @Test
    void aZoneWithoutClockChangesNamesNone() {
        assertThat(UserTimeZoneRule.forUser(ZoneId.of("Asia/Tokyo"), DECEMBER)).contains("Asia/Tokyo (UTC+09:00 now).");
        assertThat(UserTimeZoneRule.forUser(ZoneId.of("UTC"), DECEMBER)).contains("UTC (UTC+00:00 now).");
    }

    @Test
    void aSharedChatNamesTheOwnersZoneAndNoUser() {
        assertThat(UserTimeZoneRule.forSharedChat(ZoneId.of("America/Denver"), DECEMBER))
                .startsWith("**Dates and times:** Times in this conversation are shown in America/Denver, its owner's time zone "
                        + "(UTC-07:00 now; UTC-06:00 from March 14, 2027).")
                .contains("Never shift a date that has no time.")
                .contains("Never talk about the time zone itself")
                .doesNotContain("user's time zone");
    }
}
