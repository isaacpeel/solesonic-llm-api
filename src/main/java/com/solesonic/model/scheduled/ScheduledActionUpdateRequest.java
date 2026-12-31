package com.solesonic.model.scheduled;

import java.time.LocalDateTime;

/** An absent field is left unchanged. */
public record ScheduledActionUpdateRequest(String title,
                                           String instructions,
                                           LocalDateTime startsAt,
                                           ActionRepeat repeats,
                                           ActionStatus status) {
}
