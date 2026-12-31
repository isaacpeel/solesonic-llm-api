package com.solesonic.service.scheduled;

import com.solesonic.model.scheduled.ActionRepeat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class ActionScheduleTest {
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

    /** 2026-12-30 is a Wednesday. */
    @ParameterizedTest
    @CsvSource({
            "DAILY,    2026-12-30T07:00, 2026-12-30T06:59, 2026-12-30T07:00",
            "DAILY,    2026-12-30T07:00, 2026-12-30T07:00, 2026-12-31T07:00",
            "DAILY,    2027-01-05T07:00, 2026-12-30T08:00, 2027-01-05T07:00",
            "WEEKDAYS, 2027-01-01T07:00, 2027-01-01T07:00, 2027-01-04T07:00",
            "WEEKDAYS, 2027-01-02T07:00, 2026-12-30T07:00, 2027-01-04T07:00",
            "WEEKLY,   2026-12-30T07:00, 2026-12-30T07:00, 2027-01-06T07:00",
            "MONTHLY,  2027-01-31T07:00, 2027-01-31T07:00, 2027-02-28T07:00",
            "MONTHLY,  2027-01-31T07:00, 2027-02-28T07:00, 2027-03-31T07:00"})
    void findsTheNextRun(ActionRepeat repeats, LocalDateTime startsAt, LocalDateTime after, LocalDateTime expected) {
        assertThat(ActionSchedule.next(startsAt, repeats, NEW_YORK, after.atZone(NEW_YORK))).contains(expected.atZone(NEW_YORK));
    }

    @Test
    void aOneTimeActionRunsOnce() {
        LocalDateTime startsAt = LocalDateTime.parse("2026-12-30T07:00");

        assertThat(ActionSchedule.next(startsAt, ActionRepeat.ONCE, NEW_YORK, startsAt.minusMinutes(1).atZone(NEW_YORK))).contains(startsAt.atZone(NEW_YORK));
        assertThat(ActionSchedule.next(startsAt, ActionRepeat.ONCE, NEW_YORK, startsAt.atZone(NEW_YORK))).isEmpty();
    }

    /** The clocks go forward on 2027-03-14 in New York. */
    @Test
    void aDailyActionKeepsItsLocalTimeAcrossAClockChange() {
        LocalDateTime startsAt = LocalDateTime.parse("2027-03-13T07:00");

        assertThat(ActionSchedule.next(startsAt, ActionRepeat.DAILY, NEW_YORK, startsAt.atZone(NEW_YORK)).orElseThrow().toInstant())
                .isEqualTo(ZonedDateTime.parse("2027-03-14T11:00:00Z").toInstant());
    }
}
