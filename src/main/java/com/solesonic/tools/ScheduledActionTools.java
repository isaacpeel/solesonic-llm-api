package com.solesonic.tools;

import com.solesonic.exception.scheduled.ScheduledActionException;
import com.solesonic.model.scheduled.ActionKind;
import com.solesonic.model.scheduled.ActionRepeat;
import com.solesonic.model.scheduled.ActionStatus;
import com.solesonic.model.scheduled.ScheduledAction;
import com.solesonic.model.scheduled.ScheduledActionSummary;
import com.solesonic.service.scheduled.ActionSchedule;
import com.solesonic.service.scheduled.ScheduledActionApproval;
import com.solesonic.service.scheduled.ScheduledActionService;
import com.solesonic.service.user.UserPreferencesService;
import com.solesonic.util.PromptQuoting;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.solesonic.mcp.client.IdentityToolCallback.USER_ID;
import static com.solesonic.service.prompt.PromptService.CHAT_ID;

/**
 * Reminders and scheduled prompts, set up in chat. The user is always the one whose turn it is, never an argument. A prompt is
 * saved only once the user has approved its card.
 */
@Component
public class ScheduledActionTools implements LocalTool {
    public static final String SCHEDULE_ACTION = "schedule_action";
    public static final String LIST_SCHEDULED_ACTIONS = "list_scheduled_actions";
    public static final String DELETE_SCHEDULED_ACTION = "delete_scheduled_action";

    private final ScheduledActionService scheduledActionService;
    private final ScheduledActionApproval approval;
    private final UserPreferencesService userPreferencesService;

    public ScheduledActionTools(ScheduledActionService scheduledActionService, ScheduledActionApproval approval,
                                UserPreferencesService userPreferencesService) {
        this.scheduledActionService = scheduledActionService;
        this.approval = approval;
        this.userPreferencesService = userPreferencesService;
    }

    @Tool(name = SCHEDULE_ACTION, description = "Sets a reminder for the user, or schedules a request to run later for them. The result arrives "
            + "as a new chat with a notification. A scheduled request can search the web and read the user's Gmail, calendar and tasks if Google is connected; it "
            + "can't send or change anything. The user approves a scheduled request on a card that this shows, so don't ask first.")
    public String scheduleAction(
            @ToolParam(description = "REMINDER to give the user a message at that time, as in 'remind me to call Sam'. PROMPT to do some work at "
                    + "that time and deliver the result, as in 'every morning summarize my unread email'.") ActionKind kind,
            @ToolParam(description = "A short name, at most 8 words.") String title,
            @ToolParam(description = "For REMINDER, the message to show, addressed to the user, such as 'Call Sam about the invoice'. For PROMPT, "
                    + "the full request. It runs without this conversation, so include every name, detail and link it needs, "
                    + "but not the schedule.") String instructions,
            @ToolParam(description = "The first time it runs, in the user's local time, as yyyy-MM-ddTHH:mm, such as 2027-01-15T07:00. Work it out from "
                    + "the current date and time.") String startsAt,
            @ToolParam(required = false, description = "ONCE (the default), DAILY, WEEKDAYS, WEEKLY (on the first run's day of the week) or "
                    + "MONTHLY (on its day of the month).") ActionRepeat repeats,
            ToolContext toolContext) {
        UUID userId = id(toolContext, USER_ID);
        UUID chatId = id(toolContext, CHAT_ID);
        ZoneId zone = userPreferencesService.getZone(userId);

        try {
            ScheduledAction draft = scheduledActionService.draft(userId, kind, title, instructions, LocalDateTime.parse(startsAt.strip()), repeats,
                    SecurityContextHolder.getContext().getAuthentication());

            if (kind == ActionKind.PROMPT && !approval.approved(chatId, draft, zone)) {
                return "The user didn't approve it, so nothing was scheduled. Say so briefly, and don't call this again unless they ask.";
            }

            return "Scheduled. Tell the user briefly when it runs: " + line(scheduledActionService.save(draft), zone);
        } catch (DateTimeParseException exception) {
            return "Nothing was scheduled: startsAt must look like 2027-01-15T07:00.";
        } catch (ScheduledActionException exception) {
            return "Nothing was scheduled: " + exception.getMessage();
        }
    }

    @Tool(name = LIST_SCHEDULED_ACTIONS, description = "Lists the user's reminders and scheduled actions, with their ids and next run times.")
    public String listScheduledActions(ToolContext toolContext) {
        UUID userId = id(toolContext, USER_ID);
        ZoneId zone = userPreferencesService.getZone(userId);
        List<ScheduledActionSummary> actions = scheduledActionService.list(userId);

        return actions.isEmpty() ? "There are no reminders or scheduled actions."
                : actions.stream().map(action -> line(action, zone)).collect(Collectors.joining("\n"));
    }

    @Tool(name = DELETE_SCHEDULED_ACTION, description = "Deletes one of the user's reminders or scheduled actions. Only when the user asks for it. "
            + "To change one, delete it and schedule it again.")
    public String deleteScheduledAction(@ToolParam(description = "Its id, from list_scheduled_actions.") String actionId, ToolContext toolContext) {
        try {
            return "Deleted " + PromptQuoting.quote(scheduledActionService.delete(id(toolContext, USER_ID), UUID.fromString(actionId.strip())).title()) + ".";
        } catch (ScheduledActionException | IllegalArgumentException exception) {
            return "Nothing was deleted: there is no scheduled action with that id. Call " + LIST_SCHEDULED_ACTIONS + " for the ids.";
        }
    }

    private static String line(ScheduledActionSummary action, ZoneId zone) {
        return "id=" + action.id() + " kind=" + action.kind() + " title=" + PromptQuoting.quote(action.title())
                + " instructions=" + PromptQuoting.quote(action.instructions())
                + (action.status() == ActionStatus.PAUSED ? " (paused)" : " next run: " + ActionSchedule.describe(action.nextRunAt(), zone))
                + " repeats: " + action.repeats().label();
    }

    private static UUID id(ToolContext toolContext, String key) {
        if (toolContext.getContext().get(key) instanceof UUID id) {
            return id;
        }

        throw new IllegalStateException("No " + key + " in the tool context of a scheduled action tool");
    }
}
