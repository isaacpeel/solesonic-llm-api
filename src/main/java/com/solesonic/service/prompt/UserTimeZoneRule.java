package com.solesonic.service.prompt;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.zone.ZoneOffsetTransition;
import java.util.Locale;

/**
 * The prompt block that tells a model which time zone to show times in. Code converts the times it has as
 * data; this is for the ones a model reads in text, so it carries the zone's offset now and its next clock
 * change rather than leaving the model to recall them.
 * <p>
 * The agents write the same block ({@code zone_rule} in solesonic-agents' {@code a2a_service/zones.py}).
 */
final class UserTimeZoneRule {
    private static final DateTimeFormatter CHANGE_DATE = DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.US);

    private static final String BLOCK = "**Dates and times:** %s. Show every date and time in it, with the zone's abbreviation, "
            + "unless the user asks for another zone. Use the offset in force on the date you are showing. Never shift a date "
            + "that has no time. If a source doesn't give a time's zone, show the time as given. Leave times already in %s zone "
            + "as they are. Never talk about the time zone itself or say that times were converted, unless asked: the "
            + "abbreviation is enough.";

    private UserTimeZoneRule() {
    }

    /** The block for a private chat. */
    static String forUser(ZoneId zone, Instant now) {
        return BLOCK.formatted("The user's time zone is " + zone.getId() + " (" + offsets(zone, now) + ")", "the user's");
    }

    /** The block for a shared chat, whose times are in its owner's zone whoever asks. */
    static String forSharedChat(ZoneId zone, Instant now) {
        return BLOCK.formatted("Times in this conversation are shown in " + zone.getId() + ", its owner's time zone ("
                        + offsets(zone, now) + ")", "that");
    }

    private static String offsets(ZoneId zone, Instant now) {
        String current = utc(zone.getRules().getOffset(now)) + " now";
        ZoneOffsetTransition change = zone.getRules().nextTransition(now);

        return change == null ? current
                : current + "; " + utc(change.getOffsetAfter()) + " from " + change.getInstant().atZone(zone).format(CHANGE_DATE);
    }

    private static String utc(ZoneOffset offset) {
        return "UTC" + (offset.equals(ZoneOffset.UTC) ? "+00:00" : offset.getId());
    }
}
