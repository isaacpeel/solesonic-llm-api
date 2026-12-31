package com.solesonic.model.scheduled;

import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.UUID;

public record ScheduledActionSummary(UUID id,
                                     ActionKind kind,
                                     String title,
                                     String instructions,
                                     LocalDateTime startsAt,
                                     ActionRepeat repeats,
                                     ActionStatus status,
                                     ZonedDateTime nextRunAt,
                                     ZonedDateTime lastRunAt,
                                     UUID lastChatId) {

    public static ScheduledActionSummary of(ScheduledAction action) {
        return new ScheduledActionSummary(action.getId(), action.getKind(), action.getTitle(), action.getInstructions(), action.getStartsAt(),
                action.getRepeats(), action.getStatus(), action.getNextRunAt(), action.getLastRunAt(), action.getLastChatId());
    }
}
