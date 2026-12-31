package com.solesonic.task;

import com.solesonic.model.push.PushEvent;
import com.solesonic.model.scheduled.ScheduledAction;
import com.solesonic.service.push.PushNotificationService;
import com.solesonic.service.scheduled.ScheduledPromptRunner;
import com.solesonic.service.scheduled.ScheduledRunRecorder;
import com.solesonic.service.scheduled.ScheduledRunRecorder.Delivery;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ScheduledActionTaskTest {
    private final ScheduledRunRecorder recorder = mock();
    private final ScheduledPromptRunner promptRunner = mock();
    private final PushNotificationService push = mock();
    private final ScheduledActionTask task = new ScheduledActionTask(recorder, promptRunner, push, Clock.systemUTC());

    private final UUID userId = UUID.randomUUID();
    private final UUID chatId = UUID.randomUUID();

    @Test
    void deliversEveryDueReminder() {
        UUID secondChat = UUID.randomUUID();
        when(recorder.deliverReminder(any())).thenReturn(Optional.of(new Delivery(userId, chatId)), Optional.of(new Delivery(userId, secondChat)), Optional.empty());

        task.deliverReminders();

        verify(push).push(userId, new PushEvent.ScheduledActionRan(chatId, true));
        verify(push).push(userId, new PushEvent.ScheduledActionRan(secondChat, true));
    }

    @Test
    void runsADuePromptAndPushesItsChat() {
        ScheduledAction action = new ScheduledAction();
        when(recorder.claimPrompt(any())).thenReturn(Optional.of(action), Optional.empty());
        when(promptRunner.run(action)).thenReturn("The answer");
        when(recorder.finish(eq(action), eq("The answer"), any())).thenReturn(Optional.of(new Delivery(userId, chatId)));

        task.runPrompts();

        verify(push).push(userId, new PushEvent.ScheduledActionRan(chatId, false));
    }

    @Test
    void aFailedRunIsRecordedAndNotPushedWhileItWillBeTriedAgain() {
        ScheduledAction action = new ScheduledAction();
        when(recorder.claimPrompt(any())).thenReturn(Optional.of(action), Optional.empty());
        when(promptRunner.run(action)).thenThrow(new IllegalStateException("model down"));
        when(recorder.fail(eq(action), any())).thenReturn(Optional.empty());

        task.runPrompts();

        verify(recorder, never()).finish(any(), any(), any());
        verifyNoInteractions(push);
    }
}
