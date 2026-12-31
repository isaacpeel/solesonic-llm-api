package com.solesonic.tools;

import com.solesonic.service.approval.ApprovalCards;
import com.solesonic.service.approval.ApprovalCards.Card;
import com.solesonic.service.chat.events.ActivityCards;
import com.solesonic.service.google.GoogleCalendarService;
import com.solesonic.service.google.GoogleCalendarService.Agenda;
import com.solesonic.service.google.GoogleCalendarService.Event;
import com.solesonic.service.google.GoogleCalendarService.EventTime;
import com.solesonic.service.google.GoogleCalendarService.Guest;
import com.solesonic.service.google.GoogleTasksService;
import com.solesonic.service.google.GoogleTasksService.Task;
import com.solesonic.service.google.GoogleTasksService.TaskWrite;
import com.solesonic.service.user.UserPreferencesService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.solesonic.mcp.client.IdentityToolCallback.USER_ID;
import static com.solesonic.service.prompt.PromptService.CHAT_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class GoogleToolsTest {
    private static final UUID USER = UUID.randomUUID();
    private static final UUID CHAT = UUID.randomUUID();
    private static final ToolContext CONTEXT = new ToolContext(Map.of(USER_ID, USER, CHAT_ID, CHAT));

    private final GoogleCalendarService calendar = mock();
    private final GoogleTasksService tasks = mock();
    private final ApprovalCards cards = mock();
    private final ActivityCards activityCards = mock();
    private final UserPreferencesService preferences = mock();
    private final GoogleCalendarTools calendarTools = new GoogleCalendarTools(calendar, cards, activityCards, preferences);
    private final GoogleTasksTools taskTools = new GoogleTasksTools(tasks, cards);

    @BeforeEach
    void setUp() {
        when(preferences.getZone(USER)).thenReturn(ZoneOffset.UTC);
        when(calendar.get(USER, "e1")).thenReturn(new Event("e1", "Standup", null, null, new EventTime(null, "2027-01-15T09:00:00Z", null),
                new EventTime(null, "2027-01-15T09:30:00Z", null), List.of(new Guest("dana@example.com", null, null)), null));
        when(tasks.get(USER, "l1/t1")).thenReturn(new Task("t1", "Rent", null, "2027-01-31T00:00:00.000Z", "needsAction"));
    }

    @Test
    void theNamesOfferedAreTheToolsThereAre() {
        assertThat(ToolCallbacks.from(calendarTools)).extracting(GoogleToolsTest::name).containsExactlyInAnyOrderElementsOf(GoogleCalendarTools.NAMES);
        assertThat(ToolCallbacks.from(taskTools)).extracting(GoogleToolsTest::name).containsExactlyInAnyOrderElementsOf(GoogleTasksTools.NAMES);
    }

    @Test
    void eventsTheUserOnlyWantsToSeeAreACardAndNoWords() {
        Agenda agenda = oneEvent();
        LiveAnswer reply = openReply();

        calendarTools.list("2027-01-15", null, null, null, withReply(reply));

        verify(activityCards).show(CHAT, "calendar", GoogleCalendarService.card(agenda, ZoneOffset.UTC));
        assertThat(reply.finished()).isTrue();
    }

    @Test
    void aQuestionGetsTheCardAndAnAnswer() {
        oneEvent();
        LiveAnswer reply = openReply();

        assertThat(calendarTools.list("2027-01-15", null, null, GoogleCalendarTools.Purpose.ANSWER, withReply(reply)))
                .contains("Standup").endsWith(GoogleCalendarTools.SHOWN);
        verify(activityCards).show(eq(CHAT), eq("calendar"), any());
        assertThat(reply.finished()).isFalse();
    }

    /** "My unread email and today's calendar": the email still has to be reported. */
    @Test
    void theModelStillRepliesWhenAnotherToolCameFirst() {
        oneEvent();
        when(activityCards.followsAnotherTool(CHAT)).thenReturn(true);
        LiveAnswer reply = openReply();

        calendarTools.list("2027-01-15", null, null, null, withReply(reply));

        assertThat(reply.finished()).isFalse();
    }

    @Test
    void lookingAnEventUpShowsNothing() {
        oneEvent();
        LiveAnswer reply = openReply();

        assertThat(calendarTools.list("2027-01-15", null, null, GoogleCalendarTools.Purpose.LOOK_UP, withReply(reply)))
                .contains("Standup").doesNotContain("sees a card");
        verifyNoInteractions(activityCards);
        assertThat(reply.finished()).isFalse();
    }

    private Agenda oneEvent() {
        Agenda agenda = new Agenda(LocalDate.parse("2027-01-15"), LocalDate.parse("2027-01-15"), List.of(calendar.get(USER, "e1")));
        when(calendar.agenda(USER, ZoneOffset.UTC, "2027-01-15", null, null)).thenReturn(agenda);

        return agenda;
    }

    private static LiveAnswer openReply() {
        LiveAnswer reply = new LiveAnswer();
        reply.open();

        return reply;
    }

    private static ToolContext withReply(LiveAnswer reply) {
        return new ToolContext(Map.of(USER_ID, USER, CHAT_ID, CHAT, LiveAnswer.LIVE_ANSWER, reply));
    }

    @Test
    void anEmptyDayHasNoCard() {
        when(calendar.agenda(USER, ZoneOffset.UTC, "2027-01-15", null, null))
                .thenReturn(new Agenda(LocalDate.parse("2027-01-15"), LocalDate.parse("2027-01-15"), List.of()));

        assertThat(calendarTools.list("2027-01-15", null, null, null, CONTEXT)).startsWith("There are no events");
        verifyNoInteractions(activityCards);
    }

    @Test
    void aListingWithoutDaysShowsNoCardAndLeavesTheReplyOpenToTryAgain() {
        when(calendar.agenda(USER, ZoneOffset.UTC, null, null, null)).thenThrow(new IllegalArgumentException("the first day is needed."));
        LiveAnswer reply = openReply();

        assertThat(calendarTools.list(null, null, null, null, withReply(reply))).contains("the first day is needed");
        verifyNoInteractions(activityCards);
        assertThat(reply.finished()).isFalse();
    }

    @Test
    void theModelMustGiveTheFirstDay() {
        String schema = Arrays.stream(ToolCallbacks.from(calendarTools)).filter(tool -> name(tool).equals(GoogleCalendarTools.LIST))
                .findFirst().orElseThrow().getToolDefinition().inputSchema();

        assertThat(schema).containsPattern("\"required\"\\s*:\\s*\\[\\s*\"from\"\\s*]");
    }

    @Test
    void nothingIsWrittenWithoutApproval() {
        assertThat(calendarTools.create("Lunch", "2027-01-15T12:00", null, null, null, CONTEXT)).isEqualTo(GoogleCalendarTools.NOT_APPROVED);
        assertThat(calendarTools.update("e1", "Daily", null, null, null, null, CONTEXT)).isEqualTo(GoogleCalendarTools.NOT_APPROVED);
        assertThat(calendarTools.delete("e1", CONTEXT)).isEqualTo(GoogleCalendarTools.NOT_APPROVED);
        assertThat(taskTools.create("Milk", null, null, CONTEXT)).isEqualTo(GoogleCalendarTools.NOT_APPROVED);
        assertThat(taskTools.update("l1/t1", null, null, null, true, CONTEXT)).isEqualTo(GoogleCalendarTools.NOT_APPROVED);
        assertThat(taskTools.delete("l1/t1", CONTEXT)).isEqualTo(GoogleCalendarTools.NOT_APPROVED);

        verify(calendar, never()).create(any(), any());
        verify(calendar, never()).update(any(), any(), any());
        verify(calendar, never()).delete(any(), any());
        verify(tasks, never()).create(any(), any());
        verify(tasks, never()).update(any(), any(), any());
        verify(tasks, never()).delete(any(), any());
    }

    @Test
    void aRemovalsCardShowsTheEventAsGoogleHasIt() {
        when(cards.approved(eq(CHAT), any())).thenReturn(true);

        assertThat(calendarTools.delete("e1", CONTEXT)).isEqualTo("Deleted.");

        ArgumentCaptor<Card> card = ArgumentCaptor.captor();
        verify(cards).approved(eq(CHAT), card.capture());
        assertThat(card.getValue().destructive()).isTrue();
        assertThat(card.getValue().message()).isEqualTo("Delete \"Standup\" from your calendar?");
        assertThat(card.getValue().fields()).containsEntry("when", "Friday, January 15, 2027 at 9:00 AM Z to 9:30 AM Z")
                .containsEntry("guests", "1 (they won't be emailed)");
        verify(calendar).delete(USER, "e1");
    }

    @Test
    void markingATaskDoneSaysSo() {
        when(cards.approved(eq(CHAT), any())).thenReturn(true);

        assertThat(taskTools.update("l1/t1", null, null, null, true, CONTEXT)).isEqualTo("Marked as done.");

        verify(tasks).update(USER, "l1/t1", new TaskWrite(null, null, null, "completed"));
    }

    @Test
    void valuesThatDontFitAreExplainedBeforeAnyCard() {
        assertThat(calendarTools.create("Lunch", "noon", null, null, null, CONTEXT)).contains("Nothing was done", "must look like");
        assertThat(calendarTools.update("e1", null, null, null, null, null, CONTEXT)).contains("nothing to change");
        assertThat(taskTools.create(" ", null, null, CONTEXT)).contains("a title is needed");

        verifyNoInteractions(cards);
    }

    private static String name(ToolCallback callback) {
        return callback.getToolDefinition().name();
    }
}
