package com.solesonic.service.scheduled;

import com.solesonic.model.scheduled.ActionRepeat;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;

/** When an action runs. Its local time stays the same across a clock change. */
public final class ActionSchedule {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy 'at' h:mm a zzz", Locale.US);

    private ActionSchedule() {
    }

    /**
     * The first run after {@code after}; empty for a one-time action whose time has passed. A monthly action on a day that a month
     * doesn't have runs on that month's last day.
     */
    public static Optional<ZonedDateTime> next(LocalDateTime startsAt, ActionRepeat repeats, ZoneId zone, ZonedDateTime after) {
        if (repeats == ActionRepeat.ONCE) {
            return Optional.of(startsAt.atZone(zone)).filter(run -> run.isAfter(after));
        }

        LocalDate start = startsAt.toLocalDate();
        LocalDate today = after.withZoneSameInstant(zone).toLocalDate();
        LocalDate day = start.isAfter(today) ? start : today;

        while (true) {
            ZonedDateTime run = day.atTime(startsAt.toLocalTime()).atZone(zone);

            if (falls(day, start, repeats) && run.isAfter(after)) {
                return Optional.of(run);
            }

            day = day.plusDays(1);
        }
    }

    public static String describe(ZonedDateTime time, ZoneId zone) {
        return time.withZoneSameInstant(zone).format(TIME);
    }

    private static boolean falls(LocalDate day, LocalDate start, ActionRepeat repeats) {
        return switch (repeats) {
            case ONCE -> day.equals(start);
            case DAILY -> true;
            case WEEKDAYS -> day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY;
            case WEEKLY -> day.getDayOfWeek() == start.getDayOfWeek();
            case MONTHLY -> day.getDayOfMonth() == Math.min(start.getDayOfMonth(), day.lengthOfMonth());
        };
    }
}
