package com.solesonic.task;

import com.solesonic.model.push.PushEvent;
import com.solesonic.model.scheduled.ScheduledAction;
import com.solesonic.service.push.PushNotificationService;
import com.solesonic.service.scheduled.ScheduledPromptRunner;
import com.solesonic.service.scheduled.ScheduledRunRecorder;
import com.solesonic.service.scheduled.ScheduledRunRecorder.Delivery;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Delivers due reminders and runs due prompts. Each has a thread of its own rather than {@code @Scheduled}'s, which every other
 * background task shares: a reminder must not wait for a memory sweep, or for a prompt that takes minutes.
 */
@Component
public class ScheduledActionTask {
    private static final Logger log = LoggerFactory.getLogger(ScheduledActionTask.class);

    private static final long TICK_SECONDS = 15;

    private final ScheduledRunRecorder recorder;
    private final ScheduledPromptRunner promptRunner;
    private final PushNotificationService pushNotificationService;
    private final Clock clock;
    private final ScheduledExecutorService reminders = executor("reminders");
    private final ScheduledExecutorService prompts = executor("scheduled-prompts");

    public ScheduledActionTask(ScheduledRunRecorder recorder, ScheduledPromptRunner promptRunner,
                               PushNotificationService pushNotificationService, Clock clock) {
        this.recorder = recorder;
        this.promptRunner = promptRunner;
        this.pushNotificationService = pushNotificationService;
        this.clock = clock;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        reminders.scheduleWithFixedDelay(() -> guarded(this::deliverReminders), TICK_SECONDS, TICK_SECONDS, TimeUnit.SECONDS);
        prompts.scheduleWithFixedDelay(() -> guarded(this::runPrompts), TICK_SECONDS, TICK_SECONDS, TimeUnit.SECONDS);
    }

    @PreDestroy
    public void stop() {
        reminders.shutdownNow();
        prompts.shutdownNow();
    }

    void deliverReminders() {
        Optional<Delivery> delivery = recorder.deliverReminder(now());

        while (delivery.isPresent()) {
            push(delivery.get(), true);
            delivery = recorder.deliverReminder(now());
        }
    }

    void runPrompts() {
        Optional<ScheduledAction> claimed = recorder.claimPrompt(now());

        while (claimed.isPresent()) {
            run(claimed.get());
            claimed = recorder.claimPrompt(now());
        }
    }

    private void run(ScheduledAction action) {
        String answer;

        try {
            answer = promptRunner.run(action);
        } catch (RuntimeException exception) {
            log.warn("Scheduled action {} failed ({})", action.getId(), exception.getClass().getSimpleName());
            log.debug("Scheduled action {} failure", action.getId(), exception);
            recorder.fail(action, now()).ifPresent(delivery -> push(delivery, false));

            return;
        }

        recorder.finish(action, answer, now()).ifPresent(delivery -> push(delivery, false));
    }

    private void push(Delivery delivery, boolean reminder) {
        log.info("Scheduled {} delivered to chat {}", reminder ? "reminder" : "prompt", delivery.chatId());
        pushNotificationService.push(delivery.userId(), new PushEvent.ScheduledActionRan(delivery.chatId(), reminder));
    }

    /** An exception that got out would end the executor's schedule for good. */
    private static void guarded(Runnable tick) {
        try {
            tick.run();
        } catch (RuntimeException exception) {
            log.error("Scheduled actions could not be run; trying again shortly", exception);
        }
    }

    private ZonedDateTime now() {
        return ZonedDateTime.now(clock);
    }

    private static ScheduledExecutorService executor(String name) {
        return Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name(name).factory());
    }
}
