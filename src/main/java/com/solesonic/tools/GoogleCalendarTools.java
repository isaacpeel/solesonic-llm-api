package com.solesonic.tools;

import com.solesonic.service.approval.ApprovalCards;
import com.solesonic.service.approval.ApprovalCards.Card;
import com.solesonic.service.chat.events.ActivityCards;
import com.solesonic.service.google.GoogleCalendarService;
import com.solesonic.service.google.GoogleCalendarService.Agenda;
import com.solesonic.service.google.GoogleCalendarService.CalendarCard;
import com.solesonic.service.google.GoogleCalendarService.Event;
import com.solesonic.service.google.GoogleCalendarService.EventTime;
import com.solesonic.service.google.GoogleCalendarService.EventWrite;
import com.solesonic.service.google.GoogleUserApi;
import com.solesonic.service.user.UserPreferencesService;
import org.apache.commons.lang3.StringUtils;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The user's Google calendar in chat. Reading is free; each write is shown on a card first, with what the event is now read from Google
 * rather than taken from the model.
 */
@Component
public class GoogleCalendarTools implements LocalTool {
    static final String LIST = "list_calendar_events";
    static final String CREATE = "create_calendar_event";
    static final String UPDATE = "update_calendar_event";
    static final String DELETE = "delete_calendar_event";
    public static final Set<String> NAMES = Set.of(LIST, CREATE, UPDATE, DELETE);

    static final String NOT_APPROVED = "The user didn't approve it, so nothing was changed. Say so briefly, and don't try again unless they ask.";

    static final String SHOWN = "\n\nThe user sees a card in this chat with these events: their days, times, places and guests. Don't list them again. "
            + "Reply in one short sentence that answers what was asked, or points out what matters, such as two events that overlap.";

    private static final String TIME_FORMAT = "in the user's local time, as 2027-01-15T14:00, or 2027-01-15 for a whole day";

    private final GoogleCalendarService calendar;
    private final ApprovalCards approvalCards;
    private final ActivityCards activityCards;
    private final UserPreferencesService userPreferencesService;

    public GoogleCalendarTools(GoogleCalendarService calendar, ApprovalCards approvalCards, ActivityCards activityCards,
                               UserPreferencesService userPreferencesService) {
        this.calendar = calendar;
        this.approvalCards = approvalCards;
        this.activityCards = activityCards;
        this.userPreferencesService = userPreferencesService;
    }

    @Tool(name = LIST, description = "Lists events on the user's Google calendar with their ids, times, places and guests. Without dates it covers the "
            + "next 7 days.")
    public String list(@ToolParam(required = false, description = "The first day, as 2027-01-15.") String from,
                       @ToolParam(required = false, description = "The last day, included. Leave it out for the first day alone.") String to,
                       @ToolParam(required = false, description = "Words to look for in the events.") String query,
                       @ToolParam(required = false, description = "false only when you are looking an event up to change or delete it, or to answer "
                               + "about something else. Otherwise leave it out, and the user sees the events as a card.") Boolean show,
                       ToolContext toolContext) {
        ToolTurn turn = ToolTurn.of(toolContext);

        ZoneId zone = userPreferencesService.getZone(turn.userId());

        return GoogleUserApi.explained(LIST, () -> {
            Agenda agenda = calendar.agenda(turn.userId(), zone, from, to, query);
            String text = GoogleCalendarService.text(agenda, zone);

            if (agenda.events().isEmpty() || Boolean.FALSE.equals(show)) {
                return text;
            }

            activityCards.show(turn.chatId(), CalendarCard.TYPE, GoogleCalendarService.card(agenda, zone));

            return text + SHOWN;
        });
    }

    @Tool(name = CREATE, description = "Adds an event to the user's Google calendar. It shows them a card to approve, so don't ask first. It can't "
            + "invite guests or repeat an event.")
    public String create(@ToolParam(description = "The event's title.") String title,
                         @ToolParam(description = "When it starts, " + TIME_FORMAT + ".") String start,
                         @ToolParam(required = false, description = "When it ends, in the same form. Left out: one hour, or that one day.") String end,
                         @ToolParam(required = false, description = "Where it is.") String location,
                         @ToolParam(required = false, description = "Notes for the event.") String description,
                         ToolContext toolContext) {
        ToolTurn turn = ToolTurn.of(toolContext);
        ZoneId zone = userPreferencesService.getZone(turn.userId());

        return GoogleUserApi.explained(CREATE, () -> {
            String name = required(title);
            EventTime[] times = GoogleCalendarService.times(start, end, zone);
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("when", GoogleCalendarService.when(times[0], times[1], zone));
            put(fields, "location", location);
            put(fields, "description", description);

            if (!approvalCards.approved(turn.chatId(), new Card("google.event.create", "Add \"" + name + "\" to your calendar?", name, false, fields))) {
                return NOT_APPROVED;
            }

            Event created = calendar.create(turn.userId(), new EventWrite(name, StringUtils.trimToNull(description), StringUtils.trimToNull(location),
                    times[0], times[1]));

            return "Added, with id " + created.id() + ": " + GoogleCalendarService.when(created.start(), created.end(), zone);
        });
    }

    @Tool(name = UPDATE, description = "Changes an event on the user's Google calendar. Give only what changes. For a repeating event only the one "
            + "occurrence changes. It shows the user a card to approve, so don't ask first.")
    public String update(@ToolParam(description = "The event's id, from " + LIST + ".") String eventId,
                         @ToolParam(required = false, description = "A new title.") String title,
                         @ToolParam(required = false, description = "A new start, " + TIME_FORMAT + ". Give the end too, unless it should last an hour.") String start,
                         @ToolParam(required = false, description = "A new end. Needs the start too.") String end,
                         @ToolParam(required = false, description = "A new place.") String location,
                         @ToolParam(required = false, description = "New notes, replacing the old.") String description,
                         ToolContext toolContext) {
        ToolTurn turn = ToolTurn.of(toolContext);
        ZoneId zone = userPreferencesService.getZone(turn.userId());

        return GoogleUserApi.explained(UPDATE, () -> {
            if (StringUtils.isBlank(start) && StringUtils.isNotBlank(end)) {
                throw new IllegalArgumentException("a new end needs the start too.");
            }

            EventTime[] times = StringUtils.isBlank(start) ? new EventTime[2] : GoogleCalendarService.times(start, end, zone);
            Map<String, Object> changes = new LinkedHashMap<>();
            put(changes, "newTitle", title);

            if (times[0] != null) {
                changes.put("newTime", GoogleCalendarService.when(times[0], times[1], zone));
            }

            put(changes, "newLocation", location);
            put(changes, "newDescription", description);

            if (changes.isEmpty()) {
                throw new IllegalArgumentException("there is nothing to change.");
            }

            Event event = calendar.get(turn.userId(), eventId);
            Map<String, Object> fields = current(event, zone);
            fields.putAll(changes);

            if (!approvalCards.approved(turn.chatId(), new Card("google.event.update", "Change \"" + event.title() + "\"?", event.title(), false, fields))) {
                return NOT_APPROVED;
            }

            Event updated = calendar.update(turn.userId(), eventId, new EventWrite(StringUtils.trimToNull(title), StringUtils.trimToNull(description),
                    StringUtils.trimToNull(location), times[0], times[1]));

            return "Changed. It is now: " + GoogleCalendarService.when(updated.start(), updated.end(), zone);
        });
    }

    @Tool(name = DELETE, description = "Removes an event from the user's Google calendar. For a repeating event only the one occurrence goes. It shows "
            + "the user a card to approve, so don't ask first.")
    public String delete(@ToolParam(description = "The event's id, from " + LIST + ".") String eventId, ToolContext toolContext) {
        ToolTurn turn = ToolTurn.of(toolContext);
        ZoneId zone = userPreferencesService.getZone(turn.userId());

        return GoogleUserApi.explained(DELETE, () -> {
            Event event = calendar.get(turn.userId(), eventId);

            if (!approvalCards.approved(turn.chatId(),
                    new Card("google.event.delete", "Delete \"" + event.title() + "\" from your calendar?", event.title(), true, current(event, zone)))) {
                return NOT_APPROVED;
            }

            calendar.delete(turn.userId(), eventId);

            return "Deleted.";
        });
    }

    private static Map<String, Object> current(Event event, ZoneId zone) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("when", GoogleCalendarService.when(event.start(), event.end(), zone));
        put(fields, "location", event.location());

        if (!event.guests().isEmpty()) {
            fields.put("guests", event.guests().size() + " (they won't be emailed)");
        }

        return fields;
    }

    static void put(Map<String, Object> fields, String name, String value) {
        if (StringUtils.isNotBlank(value)) {
            fields.put(name, value.strip());
        }
    }

    static String required(String title) {
        if (StringUtils.isBlank(title)) {
            throw new IllegalArgumentException("a title is needed.");
        }

        return title.strip();
    }
}
