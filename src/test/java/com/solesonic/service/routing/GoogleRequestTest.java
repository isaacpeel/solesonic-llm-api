package com.solesonic.service.routing;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class GoogleRequestTest {

    @ParameterizedTest
    @ValueSource(strings = {"What's on my calendar tomorrow?", "Add lunch with Sam to my Google calendar", "add milk to my to-do list",
            "Mark the rent google task as done", "put 'call Dana' on my work calendar", "Add buy milk to my tasks"})
    void matchesTheUsersOwnCalendarAndTasks(String message) {
        assertThat(GoogleRequest.applies(message)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Makee a task to do the dishes in 15 minutes", "Make a task to do the dishes in 15 minutes", "please add a task to call Sam at 5pm",
            "Create a new task to take out the trash tonight", "can you add a task for 7:30 am: feed the cat", "add task stretch in half an hour"})
    void matchesANewTaskWithATimeOfDay(String message) {
        assertThat(GoogleRequest.applies(message)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Make a task to do the dishes", "Create a task to fix the login page", "Create a Jira task to restart the server at 5pm",
            "Add a task to the sprint for the deploy tonight", "Create a task under ABC-12 at 5pm", "Close the task I made this morning"})
    void leavesOtherTasksToTheirRoutes(String message) {
        assertThat(GoogleRequest.applies(message)).isFalse();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"Show my tasks", "Create a Jira story to sync my calendar", "Move ABC-12 to my task list", "How do calendars work?"})
    void leavesTheRestToTheirRoutes(String message) {
        assertThat(GoogleRequest.applies(message)).isFalse();
    }
}
