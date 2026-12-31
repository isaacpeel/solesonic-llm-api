package com.solesonic.service.scheduled;

import com.solesonic.model.chat.history.Chat;
import com.solesonic.model.scheduled.ActionKind;
import com.solesonic.model.scheduled.ActionRepeat;
import com.solesonic.model.scheduled.ActionStatus;
import com.solesonic.model.scheduled.ScheduledAction;
import com.solesonic.repository.scheduled.ScheduledActionRepository;
import com.solesonic.service.interest.InterestChatWriter;
import com.solesonic.service.user.UserPreferencesService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ScheduledRunRecorderTest {
    private static final ZonedDateTime NOW = ZonedDateTime.parse("2026-12-30T07:00:05Z");
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID CHAT_ID = UUID.randomUUID();

    @Mock
    private ScheduledActionRepository repository;

    @Mock
    private InterestChatWriter chatWriter;

    @Mock
    private UserPreferencesService userPreferencesService;

    private ScheduledRunRecorder recorder;

    @BeforeEach
    void setUp() {
        recorder = new ScheduledRunRecorder(repository, chatWriter, userPreferencesService);

        Chat chat = new Chat();
        chat.setId(CHAT_ID);
        lenient().when(chatWriter.write(any(), any(), any(), any(), any())).thenReturn(chat);
        lenient().when(userPreferencesService.getZone(USER_ID)).thenReturn(ZoneOffset.UTC);
        lenient().when(repository.save(any())).thenAnswer(call -> call.getArgument(0));
    }

    @Test
    void aOneTimeReminderIsDeliveredAndGone() {
        ScheduledAction reminder = action(ActionKind.REMINDER, ActionRepeat.ONCE);
        when(repository.findDueReminder(NOW)).thenReturn(Optional.of(reminder));

        assertThat(recorder.deliverReminder(NOW)).contains(new ScheduledRunRecorder.Delivery(USER_ID, CHAT_ID));

        verify(chatWriter).write(eq(USER_ID), eq("Title"), isNull(), eq("**Reminder:** Call Sam"), eq(NOW));
        verify(repository).delete(reminder);
    }

    @Test
    void aRepeatingPromptIsDeliveredAndMovedToItsNextRun() {
        ScheduledAction action = claimed(ActionRepeat.DAILY);

        assertThat(recorder.finish(action, "The answer", NOW)).isPresent();

        assertThat(action.getNextRunAt()).isEqualTo(ZonedDateTime.parse("2026-12-31T07:00:00Z"));
        assertThat(action.getLastChatId()).isEqualTo(CHAT_ID);
    }

    @Test
    void anActionChangedDuringItsRunDropsTheAnswer() {
        ScheduledAction action = claimed(ActionRepeat.DAILY);
        ScheduledAction stale = action(ActionKind.PROMPT, ActionRepeat.DAILY);
        stale.setId(action.getId());
        stale.setNextRunAt(action.getNextRunAt().minusMinutes(1));

        assertThat(recorder.finish(stale, "The answer", NOW)).isEmpty();
        verifyNoInteractions(chatWriter);
    }

    @Test
    void aFailedRunIsTriedAgainAndThenReported() {
        ScheduledAction action = claimed(ActionRepeat.DAILY);

        assertThat(recorder.fail(action, NOW)).isEmpty();
        assertThat(action.getNextRunAt()).isEqualTo(NOW.plus(ScheduledRunRecorder.RETRY));
        assertThat(recorder.fail(action, NOW)).isEmpty();
        assertThat(recorder.fail(action, NOW)).isPresent();

        verify(chatWriter).write(any(), any(), any(), contains("I couldn't finish this scheduled action. I'll try again on Thursday, December 31, 2026"), any());
        assertThat(action.getFailures()).isZero();
        assertThat(action.getNextRunAt()).isEqualTo(ZonedDateTime.parse("2026-12-31T07:00:00Z"));
    }

    private ScheduledAction claimed(ActionRepeat repeats) {
        ScheduledAction action = action(ActionKind.PROMPT, repeats);
        when(repository.findDuePrompt(NOW)).thenReturn(Optional.of(action));
        ScheduledAction claimed = recorder.claimPrompt(NOW).orElseThrow();
        assertThat(claimed.getNextRunAt()).isEqualTo(NOW.plus(ScheduledRunRecorder.LEASE));
        when(repository.lockByIdAndUserId(action.getId(), USER_ID)).thenReturn(Optional.of(action));

        return claimed;
    }

    private static ScheduledAction action(ActionKind kind, ActionRepeat repeats) {
        ScheduledAction action = new ScheduledAction();
        action.setId(UUID.randomUUID());
        action.setUserId(USER_ID);
        action.setKind(kind);
        action.setTitle("Title");
        action.setInstructions("Call Sam");
        action.setStartsAt(LocalDateTime.parse("2026-12-30T07:00"));
        action.setRepeats(repeats);
        action.setStatus(ActionStatus.ACTIVE);
        action.setNextRunAt(ZonedDateTime.parse("2026-12-30T07:00:00Z"));

        return action;
    }
}
