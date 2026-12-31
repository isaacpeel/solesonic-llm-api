package com.solesonic.exception.scheduled;

import com.solesonic.model.scheduled.ScheduledActionErrorCode;

/** A scheduled action request that can't be served. The message reaches the client and the chat model. */
public class ScheduledActionException extends RuntimeException {
    private final ScheduledActionErrorCode errorCode;

    private ScheduledActionException(ScheduledActionErrorCode errorCode, String userSafeMessage) {
        super(userSafeMessage);
        this.errorCode = errorCode;
    }

    public static ScheduledActionException notFound() {
        return new ScheduledActionException(ScheduledActionErrorCode.ACTION_NOT_FOUND, "Scheduled action not found.");
    }

    public static ScheduledActionException invalid(String userSafeMessage) {
        return new ScheduledActionException(ScheduledActionErrorCode.INVALID_ACTION, userSafeMessage);
    }

    public static ScheduledActionException limitReached(int limit) {
        return new ScheduledActionException(ScheduledActionErrorCode.ACTION_LIMIT_REACHED,
                "There are already " + limit + " scheduled actions. Delete one first.");
    }

    public ScheduledActionErrorCode getErrorCode() {
        return errorCode;
    }
}
