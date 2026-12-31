package com.solesonic.service.routing;

import org.apache.commons.lang3.StringUtils;

import java.util.regex.Pattern;

/**
 * Whether a message plainly asks for a reminder or something repeated, which the chat model schedules. Such a message is kept from the
 * agent routes, which go by its subject: "remind me to close the Jira ticket" is not a Jira request. Matched by wording, and only where
 * it opens the request, so that a story about reminders still reaches its agent.
 */
final class ReminderRequest {
    private static final Pattern REMIND_ME = Pattern.compile(
            "\\bremind me (?:to|about|of|that|in|at|on|when|every|each|again|tomorrow|tonight|later|next|this)\\b", Pattern.CASE_INSENSITIVE);

    private static final String POLITE = "^\\W*(?:(?:hey|hi|ok|okay|please|can you|could you|would you|will you)\\W+)*";

    private static final Pattern OPENS_WITH_SCHEDULE = Pattern.compile(POLITE
            + "(?:(?:set|create|add|make|cancel|delete|remove|list|show|change|stop)\\s+(?:me\\s+)?(?:(?:up|a|an|my|the|all|that|this|of)\\s+)*"
            + "(?:reminders?|scheduled actions?)\\b"
            + "|(?:what|which)\\s+(?:are my\\s+)?(?:reminders|scheduled actions)\\b"
            + "|(?:every|each)\\s+(?:single\\s+)?(?:day|morning|afternoon|evening|night|weekday|week|month|monday|tuesday|wednesday|thursday|friday|saturday"
            + "|sunday)\\b\\W*\\s*\\w+)", Pattern.CASE_INSENSITIVE);

    private ReminderRequest() {
    }

    /** "Remind me to ...": clear enough to answer even in a chat that is pinned to an agent. */
    static boolean remindMe(String message) {
        return StringUtils.isNotBlank(message) && REMIND_ME.matcher(message).find();
    }

    static boolean applies(String message) {
        return remindMe(message) || StringUtils.isNotBlank(message) && OPENS_WITH_SCHEDULE.matcher(message).find();
    }
}
