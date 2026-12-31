package com.solesonic.tools;

import com.solesonic.service.approval.ApprovalCards;
import com.solesonic.service.approval.ApprovalCards.Card;
import com.solesonic.service.google.GoogleTasksService;
import com.solesonic.service.google.GoogleTasksService.Task;
import com.solesonic.service.google.GoogleTasksService.TaskWrite;
import com.solesonic.service.google.GoogleUserApi;
import org.apache.commons.lang3.StringUtils;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static com.solesonic.tools.GoogleCalendarTools.NOT_APPROVED;
import static com.solesonic.tools.GoogleCalendarTools.put;
import static com.solesonic.tools.GoogleCalendarTools.required;

/** The user's Google Tasks in chat, on the same terms as {@link GoogleCalendarTools}: each write is approved on a card. */
@Component
public class GoogleTasksTools implements LocalTool {
    static final String LIST = "list_google_tasks";
    static final String CREATE = "create_google_task";
    static final String UPDATE = "update_google_task";
    static final String DELETE = "delete_google_task";
    public static final Set<String> NAMES = Set.of(LIST, CREATE, UPDATE, DELETE);

    private final GoogleTasksService tasks;
    private final ApprovalCards approvalCards;

    public GoogleTasksTools(GoogleTasksService tasks, ApprovalCards approvalCards) {
        this.tasks = tasks;
        this.approvalCards = approvalCards;
    }

    @Tool(name = LIST, description = "Lists the user's unfinished Google Tasks from all their lists, with ids and the days they are due.")
    public String list(ToolContext toolContext) {
        ToolTurn turn = ToolTurn.of(toolContext);

        return GoogleUserApi.explained(LIST, () -> tasks.describe(turn.userId()));
    }

    @Tool(name = CREATE, description = "Adds a task to the user's Google Tasks. It shows them a card to approve, so don't ask first. A task has a day "
            + "but no time, and sends no alert: for a task at a time, also set a REMINDER with schedule_action. For 'remind me', use only schedule_action.")
    public String create(@ToolParam(description = "What to do.") String title,
                         @ToolParam(required = false, description = "More detail.") String notes,
                         @ToolParam(required = false, description = "The day it is due, as 2027-01-15.") String due,
                         ToolContext toolContext) {
        ToolTurn turn = ToolTurn.of(toolContext);

        return GoogleUserApi.explained(CREATE, () -> {
            String name = required(title);
            String dueDay = GoogleTasksService.due(due);
            Map<String, Object> fields = new LinkedHashMap<>();
            put(fields, "due", due);
            put(fields, "notes", notes);

            if (!approvalCards.approved(turn.chatId(), new Card("google.task.create", "Add \"" + name + "\" to your tasks?", name, false, fields))) {
                return NOT_APPROVED;
            }

            tasks.create(turn.userId(), new TaskWrite(name, StringUtils.trimToNull(notes), dueDay, null));

            return "Added.";
        });
    }

    @Tool(name = UPDATE, description = "Changes one of the user's Google Tasks, or marks it done. Give only what changes. It shows the user a card to "
            + "approve, so don't ask first.")
    public String update(@ToolParam(description = "The task's id, exactly as " + LIST + " gave it.") String taskId,
                         @ToolParam(required = false, description = "A new title.") String title,
                         @ToolParam(required = false, description = "New notes, replacing the old.") String notes,
                         @ToolParam(required = false, description = "A new day it is due, as 2027-01-15.") String due,
                         @ToolParam(required = false, description = "true to mark it done, false to reopen it.") Boolean completed,
                         ToolContext toolContext) {
        ToolTurn turn = ToolTurn.of(toolContext);

        return GoogleUserApi.explained(UPDATE, () -> {
            String dueDay = GoogleTasksService.due(due);
            Map<String, Object> changes = new LinkedHashMap<>();
            put(changes, "newTitle", title);
            put(changes, "newDue", due);
            put(changes, "newNotes", notes);

            boolean onlyCompletes = changes.isEmpty() && Boolean.TRUE.equals(completed);

            if (completed != null) {
                changes.put("done", completed ? "Yes" : "No");
            } else if (changes.isEmpty()) {
                throw new IllegalArgumentException("there is nothing to change.");
            }

            Task task = tasks.get(turn.userId(), taskId);
            Map<String, Object> fields = current(task);
            fields.putAll(changes);
            String question = onlyCompletes ? "Mark \"" + task.name() + "\" as done?" : "Change the task \"" + task.name() + "\"?";

            if (!approvalCards.approved(turn.chatId(), new Card("google.task.update", question, task.name(), false, fields))) {
                return NOT_APPROVED;
            }

            String status = completed == null ? null : completed ? GoogleTasksService.COMPLETED : GoogleTasksService.OPEN;
            tasks.update(turn.userId(), taskId, new TaskWrite(StringUtils.trimToNull(title), StringUtils.trimToNull(notes), dueDay, status));

            return onlyCompletes ? "Marked as done." : "Changed.";
        });
    }

    @Tool(name = DELETE, description = "Removes one of the user's Google Tasks. To finish one, mark it done instead. It shows the user a card to approve, "
            + "so don't ask first.")
    public String delete(@ToolParam(description = "The task's id, exactly as " + LIST + " gave it.") String taskId, ToolContext toolContext) {
        ToolTurn turn = ToolTurn.of(toolContext);

        return GoogleUserApi.explained(DELETE, () -> {
            Task task = tasks.get(turn.userId(), taskId);

            if (!approvalCards.approved(turn.chatId(),
                    new Card("google.task.delete", "Delete the task \"" + task.name() + "\"?", task.name(), true, current(task)))) {
                return NOT_APPROVED;
            }

            tasks.delete(turn.userId(), taskId);

            return "Deleted.";
        });
    }

    private static Map<String, Object> current(Task task) {
        Map<String, Object> fields = new LinkedHashMap<>();
        put(fields, "due", task.dueDay() == null ? null : task.dueDay().toString());
        put(fields, "notes", task.notes());

        return fields;
    }
}
