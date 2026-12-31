package com.solesonic.service.scheduled;

import com.solesonic.model.scheduled.ActionStatus;
import com.solesonic.model.scheduled.ScheduledAction;
import com.solesonic.repository.scheduled.ScheduledActionRepository;
import com.solesonic.service.interest.InterestChatWriter;
import com.solesonic.service.user.UserPreferencesService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

/**
 * The bookkeeping of a run, each step its own short transaction, so no lock is held during a model call. The chat and the next run are
 * written together, so nothing is delivered twice or lost.
 */
@Service
public class ScheduledRunRecorder {
    static final Duration LEASE = Duration.ofMinutes(30);
    static final Duration RETRY = Duration.ofMinutes(5);
    static final int MAX_ATTEMPTS = 3;

    private final ScheduledActionRepository repository;
    private final InterestChatWriter chatWriter;
    private final UserPreferencesService userPreferencesService;

    public ScheduledRunRecorder(ScheduledActionRepository repository, InterestChatWriter chatWriter, UserPreferencesService userPreferencesService) {
        this.repository = repository;
        this.chatWriter = chatWriter;
        this.userPreferencesService = userPreferencesService;
    }

    /** A chat to push to its owner, once its transaction has committed. */
    public record Delivery(UUID userId, UUID chatId) {
    }

    /** Delivers the reminder that has been due longest; empty when none is due. */
    @Transactional
    public Optional<Delivery> deliverReminder(ZonedDateTime now) {
        return repository.findDueReminder(now)
                .map(action -> deliver(action, "**Reminder:** " + action.getInstructions(), now));
    }

    /**
     * Takes the prompt that has been due longest, by moving its next run past a lease: a run that dies is tried again after it.
     */
    @Transactional
    public Optional<ScheduledAction> claimPrompt(ZonedDateTime now) {
        return repository.findDuePrompt(now).map(action -> {
            //Postgres keeps microseconds, and the lease is compared when the run ends.
            action.setNextRunAt(now.plus(LEASE).truncatedTo(ChronoUnit.MICROS));

            return repository.save(action);
        });
    }

    /** Empty when the action was changed, paused or deleted during the run, whose answer is then dropped. */
    @Transactional
    public Optional<Delivery> finish(ScheduledAction claimed, String answer, ZonedDateTime now) {
        return held(claimed).map(action -> deliver(action, answer, now));
    }

    /** Tries again shortly, and after {@link #MAX_ATTEMPTS} tells the user in a chat and moves on to the next run. */
    @Transactional
    public Optional<Delivery> fail(ScheduledAction claimed, ZonedDateTime now) {
        return held(claimed).flatMap(action -> {
            int failures = action.getFailures() + 1;

            if (failures < MAX_ATTEMPTS) {
                action.setFailures(failures);
                action.setNextRunAt(now.plus(RETRY));
                repository.save(action);

                return Optional.empty();
            }

            ZoneId zone = userPreferencesService.getZone(action.getUserId());
            String next = ActionSchedule.next(action.getStartsAt(), action.getRepeats(), zone, now)
                    .map(run -> "I'll try again on " + ActionSchedule.describe(run, zone) + ".")
                    .orElse("It won't run again. Ask me here if you still want it.");

            return Optional.of(deliver(action, "I couldn't finish this scheduled action. " + next + "\n\nWhat you asked for: "
                    + action.getInstructions(), now));
        });
    }

    private Optional<ScheduledAction> held(ScheduledAction claimed) {
        return repository.lockByIdAndUserId(claimed.getId(), claimed.getUserId())
                .filter(action -> action.getStatus() == ActionStatus.ACTIVE && action.getNextRunAt().isEqual(claimed.getNextRunAt()));
    }

    private Delivery deliver(ScheduledAction action, String text, ZonedDateTime now) {
        UUID userId = action.getUserId();
        UUID chatId = chatWriter.write(userId, action.getTitle(), null, text, now).getId();

        ActionSchedule.next(action.getStartsAt(), action.getRepeats(), userPreferencesService.getZone(userId), now)
                .ifPresentOrElse(next -> {
                    action.setNextRunAt(next);
                    action.setLastRunAt(now);
                    action.setLastChatId(chatId);
                    action.setFailures(0);
                    repository.save(action);
                }, () -> repository.delete(action));

        return new Delivery(userId, chatId);
    }
}
