package com.solesonic.service.google;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.solesonic.util.PromptQuoting;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * A user's Google Tasks. New tasks go on their default list. Google keeps only the day a task is due, never a time.
 */
@Service
public class GoogleTasksService {
    private static final String API = "https://tasks.googleapis.com/tasks/v1";
    private static final String DEFAULT_LIST = "@default";
    private static final int MAX_LISTS = 20;
    private static final int MAX_TASKS = 100;
    private static final int MAX_NOTES_CHARACTERS = 1000;

    public static final String COMPLETED = "completed";
    public static final String OPEN = "needsAction";

    private final GoogleUserApi googleUserApi;

    public GoogleTasksService(GoogleUserApi googleUserApi) {
        this.googleUserApi = googleUserApi;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Task(String id, String title, String notes, String due, String status) {
        public String name() {
            return StringUtils.defaultIfBlank(title, "(no title)");
        }

        public @Nullable LocalDate dueDay() {
            return StringUtils.isBlank(due) ? null : LocalDate.parse(due.substring(0, 10));
        }
    }

    /** What to write; an absent field is left as it is. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TaskWrite(String title, String notes, String due, String status) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record TaskList(String id, String title) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record TaskLists(List<TaskList> items) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Tasks(List<Task> items) {
    }

    private record Listed(TaskList list, Task task) {
    }

    /** Every unfinished task on every list, the soonest due first and those with no day last. */
    public String describe(UUID userId) {
        TaskLists lists = googleUserApi.call(userId, HttpMethod.GET, uri("/users/@me/lists?maxResults=" + MAX_LISTS), null, TaskLists.class);
        List<Listed> open = new ArrayList<>();

        if (lists != null && lists.items() != null) {
            for (TaskList list : lists.items()) {
                Tasks tasks = googleUserApi.call(userId, HttpMethod.GET,
                        uri("/lists/{list}/tasks?showCompleted=false&maxResults=" + MAX_TASKS, list.id()), null, Tasks.class);

                if (tasks != null && tasks.items() != null) {
                    tasks.items().forEach(task -> open.add(new Listed(list, task)));
                }
            }
        }

        if (open.isEmpty()) {
            return "There are no unfinished tasks.";
        }

        return open.stream()
                .sorted(Comparator.comparing((Listed listed) -> listed.task().dueDay(), Comparator.nullsLast(Comparator.naturalOrder())))
                .map(listed -> "id=" + listed.list().id() + "/" + listed.task().id() + " title=" + PromptQuoting.quote(listed.task().name())
                        + " list=" + PromptQuoting.quote(listed.list().title())
                        + " due: " + (listed.task().dueDay() == null ? "no date" : listed.task().dueDay())
                        + (StringUtils.isBlank(listed.task().notes()) ? ""
                        : " notes=" + PromptQuoting.quote(StringUtils.left(listed.task().notes(), MAX_NOTES_CHARACTERS))))
                .collect(Collectors.joining("\n"));
    }

    /** @param reference {@code <list>/<task>}, as {@link #describe} gives it */
    public Task get(UUID userId, String reference) {
        return found(googleUserApi.call(userId, HttpMethod.GET, task(reference), null, Task.class));
    }

    public Task create(UUID userId, TaskWrite task) {
        return found(googleUserApi.call(userId, HttpMethod.POST, uri("/lists/{list}/tasks", DEFAULT_LIST), task, Task.class));
    }

    public Task update(UUID userId, String reference, TaskWrite changes) {
        return found(googleUserApi.call(userId, HttpMethod.PATCH, task(reference), changes, Task.class));
    }

    public void delete(UUID userId, String reference) {
        googleUserApi.call(userId, HttpMethod.DELETE, task(reference), null, Void.class);
    }

    /** Google's form of a day; null for none. */
    public static @Nullable String due(@Nullable String day) {
        return StringUtils.isBlank(day) ? null : GoogleCalendarService.day(day) + "T00:00:00.000Z";
    }

    private static URI task(String reference) {
        String[] ids = StringUtils.split(StringUtils.trimToEmpty(reference), '/');

        if (ids.length != 2) {
            throw new IllegalArgumentException("the id must be exactly as the task list gave it.");
        }

        return uri("/lists/{list}/tasks/{task}", (Object[]) ids);
    }

    private static URI uri(String path, Object... values) {
        return UriComponentsBuilder.fromUriString(API + path).encode().buildAndExpand(values).toUri();
    }

    private static Task found(@Nullable Task task) {
        if (task == null) {
            throw new IllegalStateException("Google returned no task");
        }

        return task;
    }
}
