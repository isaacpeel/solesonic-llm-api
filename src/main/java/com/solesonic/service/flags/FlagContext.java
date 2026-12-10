package com.solesonic.service.flags;

import org.jspecify.annotations.Nullable;

import java.util.UUID;

/**
 * Who a flag is evaluated for. Unleash targets users by {@code userId} (the llm-api user id), and keeps a gradual
 * rollout sticky per user.
 *
 * @param userId the user the flag is checked for; with none, a flag that targets users is off
 * @param chatId the conversation, when there is one, sent as Unleash's {@code sessionId}
 */
public record FlagContext(@Nullable UUID userId, @Nullable UUID chatId) {

    public static FlagContext forUser(@Nullable UUID userId) {
        return new FlagContext(userId, null);
    }
}
