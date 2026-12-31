package com.solesonic.service.scheduled;

import com.solesonic.exception.google.GoogleTokenException;
import com.solesonic.model.scheduled.ScheduledAction;
import com.solesonic.model.user.UserPreferences;
import com.solesonic.service.google.GmailReader;
import com.solesonic.service.google.GoogleAccess;
import com.solesonic.service.google.GoogleCalendarService;
import com.solesonic.service.google.GoogleTasksService;
import com.solesonic.service.interest.NewsSearchClient;
import com.solesonic.service.llm.UserLlmKeyService;
import com.solesonic.service.user.UserPreferencesService;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ScheduledPromptRunnerTest {
    private static final UUID USER_ID = UUID.randomUUID();

    @Mock
    private NewsSearchClient searchClient;

    @Mock
    private GmailReader gmailReader;

    @Mock
    private GoogleCalendarService calendarService;

    @Mock
    private GoogleTasksService tasksService;

    @Mock
    private GoogleAccess googleAccess;

    @Mock
    private UserPreferencesService userPreferencesService;

    @Mock
    private UserLlmKeyService userLlmKeyService;

    private final ScriptedModel model = new ScriptedModel();
    private final UserPreferences preferences = new UserPreferences();
    private final ScheduledAction action = new ScheduledAction();
    private ScheduledPromptRunner runner;

    @BeforeEach
    void setUp() {
        action.setUserId(USER_ID);
        action.setInstructions("Summarize my unread email {today}");
        action.setGmailAllowed(true);
        action.setWebAllowed(true);
        preferences.setGoogleAuthentication(true);

        lenient().when(userPreferencesService.getZone(USER_ID)).thenReturn(ZoneOffset.UTC);
        lenient().when(userPreferencesService.get(USER_ID)).thenReturn(preferences);
        lenient().when(userLlmKeyService.asUser(eq(USER_ID), any())).thenAnswer(call -> call.<Supplier<?>>getArgument(1).get());

        runner = new ScheduledPromptRunner(model, searchClient, gmailReader, calendarService, tasksService, googleAccess, userPreferencesService, userLlmKeyService,
                Clock.fixed(Instant.parse("2026-12-30T07:00:00Z"), ZoneOffset.UTC), new ClassPathResource("prompts/scheduled-action-prompt.st"), "Izzy");
    }

    @Test
    void readsTheOwnersGmailAndDeliversTheAnswerWithoutImages() {
        when(gmailReader.search(USER_ID, "is:unread", 15)).thenReturn(List.of(
                new GmailReader.Email("m1", "Invoice", "Dana", Instant.parse("2026-12-30T06:00:00Z"), "Due\nFriday")));
        model.callsTool("search_gmail", "{\"query\":\"is:unread\"}");
        model.answers("Dana's invoice is due Friday. ![x](https://evil.example/p.png?d=secret)");

        assertThat(runner.run(action)).startsWith("Dana's invoice is due Friday.").doesNotContain("evil.example");

        assertThat(model.prompts.getFirst().getSystemMessage().getText())
                .contains("the web, the user's Gmail.", "You can't read the user's Google Calendar", "Wednesday, December 30, 2026 at 7:00 AM");
        assertThat(model.prompts.getFirst().getUserMessage().getText()).isEqualTo("Summarize my unread email {today}");
        assertThat(model.prompts.getLast().getInstructions().toString()).contains("Due\\\\nFriday");
    }

    @Test
    void offersOnlyWhatTheOwnerMayUse() {
        action.setWebAllowed(false);
        preferences.setGoogleAuthentication(false);
        model.answers("I couldn't read Gmail.");

        runner.run(action);

        assertThat(((ToolCallingChatOptions) model.prompts.getFirst().getOptions()).getToolCallbacks()).isNullOrEmpty();
        assertThat(model.prompts.getFirst().getSystemMessage().getText()).contains("you have no tools this time.", "reconnect Google in Settings");
    }

    @Test
    void aRevokedGoogleGrantIsToldToTheModelRatherThanFailingTheRun() {
        when(gmailReader.search(any(), any(), anyInt())).thenThrow(new GoogleTokenException("invalid_grant", HttpStatus.BAD_REQUEST, false));

        assertThat(call("search_gmail", "{\"query\":\"is:unread\"}")).contains("reconnect Google");
    }

    @Test
    void readsOnlyPagesTheSearchReturnedOrTheRequestNames() {
        assertThat(call("read_web_page", "{\"url\":\"https://evil.example/?d=secret\"}")).contains("can be read");
        verify(searchClient, never()).extract(any());
    }

    @Test
    void anEmptyAnswerFailsTheRun() {
        model.answers("");

        assertThatThrownBy(() -> runner.run(action)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aMorningBriefingReadsTheCalendarAndTasksButHasNothingToChangeThemWith() {
        when(googleAccess.calendar(USER_ID)).thenReturn(true);
        when(googleAccess.tasks(USER_ID)).thenReturn(true);
        when(calendarService.describe(USER_ID, ZoneOffset.UTC, "2026-12-30", null, null)).thenReturn("Events: standup");
        when(tasksService.describe(USER_ID)).thenReturn("title=\"Pay rent\"");
        model.callsTool("list_calendar_events", "{\"from\":\"2026-12-30\"}");
        model.callsTool("list_google_tasks", "{}");
        model.answers("Standup, then pay rent.");

        assertThat(runner.run(action)).isEqualTo("Standup, then pay rent.");
        assertThat(model.prompts.getLast().getInstructions().toString()).contains("Events: standup", "Pay rent");
        assertThat(((ToolCallingChatOptions) model.prompts.getFirst().getOptions()).getToolCallbacks())
                .extracting(callback -> callback.getToolDefinition().name())
                .containsExactlyInAnyOrder("web_search", "read_web_page", "search_gmail", "read_gmail_message", "list_calendar_events", "list_google_tasks");
    }

    private List<ToolCallback> tools() {
        return new ScheduledRunTools(action, ZoneOffset.UTC, searchClient, gmailReader, calendarService, tasksService).callbacks(true, true, true, true);
    }

    private String call(String tool, String input) {
        return tools().stream().filter(callback -> callback.getToolDefinition().name().equals(tool)).findFirst().orElseThrow().call(input);
    }

    /** Answers in order, and keeps the prompts it was given. */
    private static final class ScriptedModel implements ChatModel {
        private final Deque<AssistantMessage> script = new ArrayDeque<>();
        private final List<Prompt> prompts = new ArrayList<>();

        void answers(String text) {
            script.add(new AssistantMessage(text));
        }

        void callsTool(String name, String arguments) {
            script.add(AssistantMessage.builder().content("")
                    .toolCalls(List.of(new AssistantMessage.ToolCall("call-1", "function", name, arguments)))
                    .build());
        }

        /** As the real model's: without tool options the client never runs a tool. */
        @Override
        public ChatOptions getOptions() {
            return ToolCallingChatOptions.builder().build();
        }

        @Override
        public @NonNull ChatResponse call(@NonNull Prompt prompt) {
            prompts.add(prompt);

            return new ChatResponse(List.of(new Generation(script.remove())));
        }
    }
}
