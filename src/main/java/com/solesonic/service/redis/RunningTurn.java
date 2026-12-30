package com.solesonic.service.redis;

import org.jspecify.annotations.Nullable;

import java.time.ZonedDateTime;
import java.util.UUID;

/** What it takes to finish a turn after the process that ran it is gone. */
public record RunningTurn(UUID runId, UUID chatId, UUID streamUserId, @Nullable UUID senderUserId, ZonedDateTime started,
                          @Nullable String traceId) {
}
