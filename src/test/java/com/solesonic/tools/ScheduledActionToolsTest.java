package com.solesonic.tools;

import com.solesonic.exception.scheduled.ScheduledActionException;
import com.solesonic.model.scheduled.ActionKind;
import com.solesonic.model.scheduled.ActionRepeat;
import com.solesonic.model.scheduled.ActionStatus;
import com.solesonic.model.scheduled.ScheduledAction;
import com.solesonic.model.scheduled.ScheduledActionSummary;
import com.solesonic.service.scheduled.ScheduledActionApproval;
import com.solesonic.service.scheduled.ScheduledActionService;
import com.solesonic.service.user.UserPreferencesService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;

import static com.solesonic.mcp.client.IdentityToolCallback.USER_ID;
import static com.solesonic.service.prompt.PromptService.CHAT_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ScheduledActionToolsTest {
    private static final UUID USER = UUID.randomUUID();
    private static final UUID CHAT = UUID.randomUUID();
    private static final LocalDateTime STARTS_AT = LocalDateTime.parse("2026-12-31T07:00");

    @Mock
    private ScheduledActionService service;

    @Mock
    private ScheduledActionApproval approval;

    @Mock
    private UserPreferencesService userPreferencesService;

    private final ScheduledAction draft = new ScheduledAction();
    private ScheduledActionTools tools;

    @BeforeEach
    void setUp() {
        tools = new ScheduledActionTools(service, approval, userPreferencesService);
        lenient().when(userPreferencesService.getZone(USER)).thenReturn(ZoneOffset.UTC);
        lenient().when(service.save(draft)).thenReturn(new ScheduledActionSummary(UUID.randomUUID(), ActionKind.REMINDER, "Call Sam", "Call Sam", STARTS_AT,
                ActionRepeat.ONCE, ActionStatus.ACTIVE, ZonedDateTime.parse("2026-12-31T07:00:00Z"), null, null));
    }

    @Test
    void aReminderIsSetForTheTurnsUserWithoutACard() {
        when(service.draft(eq(USER), eq(ActionKind.REMINDER), eq("Call Sam"), eq("Call Sam"), eq(STARTS_AT), any(), any())).thenReturn(draft);

        assertThat(call("REMINDER", "2026-12-31T07:00")).contains("Scheduled", "Thursday, December 31, 2026 at 7:00 AM");
        verifyNoInteractions(approval);
    }

    @Test
    void aPromptIsSavedOnlyWhenItsCardIsApproved() {
        when(service.draft(eq(USER), eq(ActionKind.PROMPT), any(), any(), any(), any(), any())).thenReturn(draft);

        assertThat(call("PROMPT", "2026-12-31T07:00")).contains("nothing was scheduled");
        verify(service, never()).save(any());

        when(approval.approved(CHAT, draft, ZoneOffset.UTC)).thenReturn(true);

        assertThat(call("PROMPT", "2026-12-31T07:00")).contains("Scheduled");
        verify(service).save(draft);
    }

    @Test
    void aBadTimeOrARefusalIsExplainedToTheModel() {
        assertThat(call("REMINDER", "tomorrow at 7")).contains("startsAt must look like");

        when(service.draft(any(), any(), any(), any(), any(), any(), any())).thenThrow(ScheduledActionException.invalid("That time has already passed."));

        assertThat(call("REMINDER", "2020-01-01T07:00")).contains("already passed");
    }

    @Test
    void deletingAnUnknownIdDeletesNothing() {
        assertThat(tools.deleteScheduledAction("the first one", context())).contains("Nothing was deleted");
    }

    private String call(String kind, String startsAt) {
        ToolCallback schedule = Arrays.stream(ToolCallbacks.from(tools))
                .filter(callback -> callback.getToolDefinition().name().equals(ScheduledActionTools.SCHEDULE_ACTION))
                .findFirst().orElseThrow();

        return schedule.call("""
                {"kind":"%s","title":"Call Sam","instructions":"Call Sam","startsAt":"%s"}""".formatted(kind, startsAt), context());
    }

    private static ToolContext context() {
        return new ToolContext(Map.of(USER_ID, USER, CHAT_ID, CHAT));
    }
}
