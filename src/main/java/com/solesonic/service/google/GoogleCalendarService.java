package com.solesonic.service.google;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.solesonic.util.PromptQuoting;
import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * A user's main Google calendar. Guests are never added or emailed: that would write to other people.
 */
@Service
public class GoogleCalendarService {
    private static final String EVENTS = "https://www.googleapis.com/calendar/v3/calendars/primary/events";
    private static final int MAX_EVENTS = 50;

    /** Which days a listing covers, told to the model the same way by every tool that lists events. */
    public static final String FROM = "The first day, as 2027-01-15. For today, give today's date.";
    public static final String TO = "The last day, included, as 2027-01-15. Leave it out when the user asked for one day, such as today or tomorrow. For "
            + "a week or another span, give its last day. When they named no time at all, give the day a week after the first.";

    private static final int MAX_GUESTS_LISTED = 10;
    private static final int MAX_DESCRIPTION_CHARACTERS = 1000;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.US);
    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a zzz", Locale.US);

    private final GoogleUserApi googleUserApi;
    private final Clock clock;

    public GoogleCalendarService(GoogleUserApi googleUserApi, Clock clock) {
        this.googleUserApi = googleUserApi;
        this.clock = clock;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Event(String id, String summary, String description, String location, EventTime start, EventTime end, List<Guest> attendees,
                        String htmlLink) {
        public String title() {
            return StringUtils.defaultIfBlank(summary, "(no title)");
        }

        /** Other people on the event. */
        public List<Guest> guests() {
            return attendees == null ? List.of() : attendees.stream().filter(guest -> !Boolean.TRUE.equals(guest.self())).toList();
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Guest(String email, String displayName, Boolean self) {
    }

    /** One of {@code date}, for a whole day, and {@code dateTime}. Nulls are sent, so that a change from one to the other clears the first. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EventTime(String date, String dateTime, String timeZone) {
    }

    /** What to write; an absent field is left as it is. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EventWrite(String summary, String description, String location, EventTime start, EventTime end) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record EventList(List<Event> items) {
    }

    /** The days asked for, both included, and the events in them, soonest first. */
    public record Agenda(LocalDate from, LocalDate to, List<Event> events) {
        boolean cutShort() {
            return events.size() == MAX_EVENTS;
        }
    }

    /**
     * An agenda as the chat's card shows it: what the UI needs and nothing it has to work out. Times are local to the user, with their
     * offset, and an all-day event's end is its last day.
     */
    public record CalendarCard(String from, String to, boolean cutShort, List<CardEvent> events) {
        /** Names this content to the UI. */
        public static final String TYPE = "calendar";
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CardEvent(String id, String title, boolean allDay, String start, String end, String location, List<String> guests, String link) {
    }

    /**
     * Events from one day to another, both included; the first day alone when no last one is given.
     *
     * @throws IllegalArgumentException with a sentence for the model, when there is no first day: guessing one would show the user days
     * they didn't ask for
     */
    public Agenda agenda(UUID userId, ZoneId zone, String from, @Nullable String to, @Nullable String query) {
        if (StringUtils.isBlank(from)) {
            throw new IllegalArgumentException("the first day is needed. Today is " + LocalDate.now(clock.withZone(zone))
                    + ". Call this again with the days the user asked for.");
        }

        LocalDate first = day(from);
        LocalDate last = StringUtils.isBlank(to) ? first : day(to);

        UriComponentsBuilder uri = UriComponentsBuilder.fromUriString(EVENTS)
                .queryParam("singleEvents", true)
                .queryParam("orderBy", "startTime")
                .queryParam("maxResults", MAX_EVENTS)
                .queryParam("timeMin", "{from}")
                .queryParam("timeMax", "{to}");

        if (StringUtils.isNotBlank(query)) {
            uri.queryParam("q", "{query}");
        }

        EventList found = googleUserApi.call(userId, HttpMethod.GET, uri.encode().buildAndExpand(Map.of(
                "from", first.atStartOfDay(zone).toInstant().toString(),
                "to", last.plusDays(1).atStartOfDay(zone).toInstant().toString(),
                "query", StringUtils.defaultString(query))).toUri(), null, EventList.class);

        return new Agenda(first, last, found == null || found.items() == null ? List.of() : found.items());
    }

    /** The agenda for a model, one line an event, quoted, because anyone can send the user an invitation. */
    public static String text(Agenda agenda, ZoneId zone) {
        String range = "from " + DAY.format(agenda.from()) + " to " + DAY.format(agenda.to());

        if (agenda.events().isEmpty()) {
            return "There are no events " + range + ".";
        }

        return "Events " + range + (agenda.cutShort() ? " (only the first " + MAX_EVENTS + ")" : "") + ":\n"
                + agenda.events().stream().map(event -> line(event, zone)).collect(Collectors.joining("\n"));
    }

    public String describe(UUID userId, ZoneId zone, String from, @Nullable String to, @Nullable String query) {
        return text(agenda(userId, zone, from, to, query), zone);
    }

    public static CalendarCard card(Agenda agenda, ZoneId zone) {
        return new CalendarCard(agenda.from().toString(), agenda.to().toString(), agenda.cutShort(),
                agenda.events().stream().filter(event -> event.start() != null).map(event -> cardEvent(event, zone)).toList());
    }

    private static CardEvent cardEvent(Event event, ZoneId zone) {
        boolean allDay = event.start().date() != null;
        String start = allDay ? event.start().date() : ISO.format(zoned(event.start(), zone));
        String end = start;

        if (allDay && event.end() != null && event.end().date() != null) {
            LocalDate last = LocalDate.parse(event.end().date()).minusDays(1);
            end = last.isAfter(LocalDate.parse(start)) ? last.toString() : start;
        } else if (!allDay && event.end() != null && event.end().dateTime() != null) {
            end = ISO.format(zoned(event.end(), zone));
        }

        return new CardEvent(event.id(), event.title(), allDay, start, end, StringUtils.trimToNull(event.location()),
                event.guests().stream().map(guest -> ObjectUtils.getIfNull(StringUtils.trimToNull(guest.displayName()), guest.email()))
                        .filter(StringUtils::isNotBlank).toList(),
                event.htmlLink());
    }

    public Event get(UUID userId, String eventId) {
        return found(googleUserApi.call(userId, HttpMethod.GET, event(eventId), null, Event.class));
    }

    public Event create(UUID userId, EventWrite event) {
        return found(googleUserApi.call(userId, HttpMethod.POST, URI.create(EVENTS + "?sendUpdates=none"), event, Event.class));
    }

    public Event update(UUID userId, String eventId, EventWrite changes) {
        return found(googleUserApi.call(userId, HttpMethod.PATCH, event(eventId), changes, Event.class));
    }

    public void delete(UUID userId, String eventId) {
        googleUserApi.call(userId, HttpMethod.DELETE, event(eventId), null, Void.class);
    }

    /**
     * The start and end of an event, from {@code yyyy-MM-ddTHH:mm} or, for whole days, {@code yyyy-MM-dd}. Without an end it lasts an hour, or
     * that one day. The last day is included, though Google's own end isn't.
     *
     * @throws IllegalArgumentException with a sentence for the model
     */
    public static EventTime[] times(String start, @Nullable String end, ZoneId zone) {
        String startText = StringUtils.trimToEmpty(start);
        String endText = StringUtils.trimToNull(end);
        boolean wholeDay = !startText.contains("T");

        if (endText != null && wholeDay == endText.contains("T")) {
            throw new IllegalArgumentException("start and end must both be dates or both have a time.");
        }

        if (wholeDay) {
            LocalDate first = day(startText);
            LocalDate last = endText == null ? first : day(endText);

            if (last.isBefore(first)) {
                throw new IllegalArgumentException("the end is before the start.");
            }

            return new EventTime[]{new EventTime(first.toString(), null, null), new EventTime(last.plusDays(1).toString(), null, null)};
        }

        LocalDateTime starts = time(startText);
        LocalDateTime ends = endText == null ? starts.plusHours(1) : time(endText);

        if (!ends.isAfter(starts)) {
            throw new IllegalArgumentException("the end is not after the start.");
        }

        return new EventTime[]{timed(starts, zone), timed(ends, zone)};
    }

    /** The event's day and times in {@code zone}. */
    public static String when(EventTime start, @Nullable EventTime end, ZoneId zone) {
        if (start == null) {
            return "at an unknown time";
        }

        if (start.date() != null) {
            LocalDate first = LocalDate.parse(start.date());
            LocalDate last = end == null || end.date() == null ? first : LocalDate.parse(end.date()).minusDays(1);

            return DAY.format(first) + (last.isAfter(first) ? " to " + DAY.format(last) : "") + ", all day";
        }

        ZonedDateTime starts = zoned(start, zone);
        ZonedDateTime ends = end == null || end.dateTime() == null ? starts : zoned(end, zone);

        return DAY.format(starts) + " at " + TIME.format(starts) + " to "
                + (ends.toLocalDate().equals(starts.toLocalDate()) ? "" : DAY.format(ends) + " at ") + TIME.format(ends);
    }

    private static String line(Event event, ZoneId zone) {
        String guests = event.guests().stream().limit(MAX_GUESTS_LISTED)
                .map(guest -> PromptQuoting.quote(ObjectUtils.getIfNull(guest.displayName(), guest.email())))
                .collect(Collectors.joining(", "));

        return "id=" + event.id() + " title=" + PromptQuoting.quote(event.title()) + " when: " + when(event.start(), event.end(), zone)
                + (StringUtils.isBlank(event.location()) ? "" : " location=" + PromptQuoting.quote(event.location()))
                + (guests.isEmpty() ? "" : " guests=" + guests)
                + (StringUtils.isBlank(event.description()) ? ""
                : " description=" + PromptQuoting.quote(StringUtils.left(event.description(), MAX_DESCRIPTION_CHARACTERS)));
    }

    private static URI event(String eventId) {
        if (StringUtils.isBlank(eventId)) {
            throw new IllegalArgumentException("an event id is needed.");
        }

        return UriComponentsBuilder.fromUriString(EVENTS + "/{id}").queryParam("sendUpdates", "none").encode().buildAndExpand(eventId.strip()).toUri();
    }

    private static Event found(@Nullable Event event) {
        if (event == null) {
            throw new IllegalStateException("Google returned no event");
        }

        return event;
    }

    private static EventTime timed(LocalDateTime time, ZoneId zone) {
        return new EventTime(null, time.atZone(zone).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME), zone.getId());
    }

    private static ZonedDateTime zoned(EventTime time, ZoneId zone) {
        return OffsetDateTime.parse(time.dateTime()).atZoneSameInstant(zone);
    }

    static LocalDate day(String text) {
        try {
            return LocalDate.parse(text.strip());
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException("a date must look like 2027-01-15.");
        }
    }

    private static LocalDateTime time(String text) {
        try {
            return LocalDateTime.parse(text);
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException("a time must look like 2027-01-15T14:00.");
        }
    }
}
