package com.solesonic.service.routing;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class ReminderRequestTest {

    @ParameterizedTest
    @ValueSource(strings = {"Remind me to call Sam at 5", "Tomorrow at 9, remind me about the Jira ticket", "can you remind me in 10 minutes to stretch",
            "Set a reminder for Friday", "what are my reminders?", "Show me my scheduled actions",
            "Every weekday at 7am summarize my unread email", "every morning, tell me the NBA scores"})
    void matchesWhatShouldBeScheduled(String message) {
        assertThat(ReminderRequest.applies(message)).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"Create a story for sending users reminders", "remind me what the NBA standings are",
            "Make a Jira story: users get an email every morning", "every day", "Which games are on every Sunday?"})
    void leavesTheRestToTheirRoutes(String message) {
        assertThat(ReminderRequest.applies(message)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Every weekday", "weekly on Monday", "every morning at 8"})
    void anAnswerToAnAgentsQuestionDoesNotLeaveItsChat(String message) {
        assertThat(ReminderRequest.remindMe(message)).isFalse();
    }
}
