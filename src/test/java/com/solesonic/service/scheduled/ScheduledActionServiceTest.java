package com.solesonic.service.scheduled;

import com.solesonic.exception.scheduled.ScheduledActionException;
import com.solesonic.model.scheduled.ActionKind;
import com.solesonic.model.scheduled.ActionRepeat;
import com.solesonic.model.scheduled.ActionStatus;
import com.solesonic.model.scheduled.ScheduledAction;
import com.solesonic.model.scheduled.ScheduledActionSummary;
import com.solesonic.model.scheduled.ScheduledActionUpdateRequest;
import com.solesonic.repository.scheduled.ScheduledActionRepository;
import com.solesonic.service.user.UserPreferencesService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ScheduledActionServiceTest {
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID ACTION_ID = UUID.randomUUID();
    private static final Authentication GMAIL_ONLY = new TestingAuthenticationToken("user", null, ScheduledActionService.GMAIL_AUTHORITY);

    @Mock
    private ScheduledActionRepository repository;

    @Mock
    private UserPreferencesService userPreferencesService;

    private ScheduledActionService service;

    @BeforeEach
    void setUp() {
        //Noon in New York.
        service = new ScheduledActionService(repository, userPreferencesService, Clock.fixed(Instant.parse("2026-12-30T17:00:00Z"), ZoneOffset.UTC));
        lenient().when(userPreferencesService.getZone(USER_ID)).thenReturn(NEW_YORK);
        lenient().when(repository.save(any())).thenAnswer(call -> call.getArgument(0));
    }

    @Test
    void aDraftRunsInTheUsersZoneAndRecordsWhatTheirRolesAllow() {
        ScheduledAction draft = draft("2026-12-31T07:00", ActionRepeat.DAILY);

        assertThat(draft.getNextRunAt().toInstant()).isEqualTo(Instant.parse("2026-12-31T12:00:00Z"));
        assertThat(draft.isGmailAllowed()).isTrue();
        assertThat(draft.isWebAllowed()).isFalse();
    }

    @Test
    void aOneTimeActionInThePastIsRefusedUnlessItOnlyJustPassed() {
        assertThatThrownBy(() -> draft("2026-12-30T09:00", null)).isInstanceOf(ScheduledActionException.class).hasMessageContaining("already passed");

        assertThat(draft("2026-12-30T11:59", null).getRepeats()).isEqualTo(ActionRepeat.ONCE);
    }

    @Test
    void thereIsALimitToHowManyAUserHas() {
        when(repository.countByUserId(USER_ID)).thenReturn((long) ScheduledActionService.MAX_ACTIONS);

        assertThatThrownBy(() -> draft("2026-12-31T07:00", null)).hasMessageContaining("Delete one first");
    }

    @Test
    void resumingWorksOutTheNextRunAgain() {
        ScheduledAction action = draft("2026-12-01T07:00", ActionRepeat.DAILY);
        action.setStatus(ActionStatus.PAUSED);
        action.setNextRunAt(ZonedDateTime.parse("2026-12-05T12:00:00Z"));
        when(repository.lockByIdAndUserId(ACTION_ID, USER_ID)).thenReturn(Optional.of(action));

        ScheduledActionSummary resumed = service.update(USER_ID, ACTION_ID,
                new ScheduledActionUpdateRequest(null, null, null, null, ActionStatus.ACTIVE), GMAIL_ONLY);

        assertThat(resumed.status()).isEqualTo(ActionStatus.ACTIVE);
        assertThat(resumed.nextRunAt().toInstant()).isEqualTo(Instant.parse("2026-12-31T12:00:00Z"));
    }

    @Test
    void anotherUsersActionIsNotFound() {
        when(repository.lockByIdAndUserId(ACTION_ID, USER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.delete(USER_ID, ACTION_ID)).hasMessage("Scheduled action not found.");
    }

    private ScheduledAction draft(String startsAt, ActionRepeat repeats) {
        return service.draft(USER_ID, ActionKind.PROMPT, "Email", "Summarize my unread email", LocalDateTime.parse(startsAt), repeats, GMAIL_ONLY);
    }
}
