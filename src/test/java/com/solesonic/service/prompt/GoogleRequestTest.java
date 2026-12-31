package com.solesonic.service.prompt;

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
    @NullAndEmptySource
    @ValueSource(strings = {"Show my tasks", "Create a Jira story to sync my calendar", "Move ABC-12 to my task list", "How do calendars work?"})
    void leavesTheRestToTheirRoutes(String message) {
        assertThat(GoogleRequest.applies(message)).isFalse();
    }
}
