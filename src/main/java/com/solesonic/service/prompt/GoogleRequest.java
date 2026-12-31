package com.solesonic.service.prompt;

import org.apache.commons.lang3.StringUtils;

import java.util.regex.Pattern;

/**
 * Whether a message is plainly about the user's own calendar or task list, which the chat model has tools for. It is kept from the agent
 * routes, because "add a task" also sounds like Jira. "My tasks" alone could be either, so it is
 * left to the routes, and naming an agent's own system leaves a message to that agent.
 */
final class GoogleRequest {
    private static final Pattern PERSONAL = Pattern.compile("\\b(?:(?:my|google) (?:\\w+ )?calendar|my agenda|google tasks?|to my tasks|my (?:task|to-?do|to do) list)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ELSEWHERE = Pattern.compile("\\b(?:jira|github|sprint|backlog|epic|story|stories|issues?|repo(?:sitory)?|pull request|[A-Z]{2,}-\\d+)\\b",
            Pattern.CASE_INSENSITIVE);

    private GoogleRequest() {
    }

    static boolean applies(String message) {
        return StringUtils.isNotBlank(message) && PERSONAL.matcher(message).find() && !ELSEWHERE.matcher(message).find();
    }
}
