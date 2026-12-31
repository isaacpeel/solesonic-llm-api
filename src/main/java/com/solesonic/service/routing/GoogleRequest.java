package com.solesonic.service.routing;

import org.apache.commons.lang3.StringUtils;

import java.util.regex.Pattern;

/**
 * Whether a message is plainly about the user's own calendar or task list, which the chat model has tools for. It is kept from the agent
 * routes, because "add a task" also sounds like Jira. "My tasks" alone could be either, so it is
 * left to the routes, and naming an agent's own system leaves a message to that agent. A new task with a time of day, as in "make a task to
 * do the dishes in 15 minutes", is the user's own: a Jira issue has none.
 */
final class GoogleRequest {
    private static final Pattern PERSONAL = Pattern.compile("\\b(?:(?:my|google) (?:\\w+ )?calendar|my agenda|google tasks?|to my tasks|my (?:task|to-?do|to do) list)\\b",
            Pattern.CASE_INSENSITIVE);
    //Loose on the verb's ending, for typing slips such as "makee".
    private static final Pattern NEW_TASK = Pattern.compile("^\\W*(?:(?:hey|hi|ok|okay|please|can you|could you|would you|will you)\\W+)*"
            + "(?:mak\\w*|add\\w*|creat\\w*|set\\w*|give)\\s+(?:me\\s+)?(?:up\\s+)?(?:(?:a|another)\\s+)?(?:new\\s+)?task\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern TIME_OF_DAY = Pattern.compile("\\b(?:in (?:\\d+|an?|half an|a few|a couple of|five|ten|fifteen|twenty|thirty) (?:minutes?|mins?|hours?|hrs?)"
            + "|at \\d{1,2}(?::\\d{2})?|\\d{1,2}(?::\\d{2})?\\s?[ap]\\.?m|noon|midnight|tonight|(?:this|tomorrow) (?:morning|afternoon|evening|night))\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ELSEWHERE = Pattern.compile("\\b(?:jira|github|sprint|backlog|epic|story|stories|issues?|repo(?:sitory)?|pull request|[A-Z]{2,}-\\d+)\\b",
            Pattern.CASE_INSENSITIVE);

    private GoogleRequest() {
    }

    static boolean applies(String message) {
        return StringUtils.isNotBlank(message) && (PERSONAL.matcher(message).find() || timedTask(message)) && !ELSEWHERE.matcher(message).find();
    }

    private static boolean timedTask(String message) {
        return NEW_TASK.matcher(message).find() && TIME_OF_DAY.matcher(message).find();
    }
}
