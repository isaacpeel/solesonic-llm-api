package com.solesonic.service.scheduled;

import com.solesonic.exception.google.GoogleTokenException;
import com.solesonic.model.scheduled.ScheduledAction;
import com.solesonic.service.google.GmailReader;
import com.solesonic.service.google.GmailReader.Email;
import com.solesonic.service.google.GoogleCalendarService;
import com.solesonic.service.google.GoogleTasksService;
import com.solesonic.service.google.GoogleUserApi;
import com.solesonic.service.interest.NewsSearchClient;
import com.solesonic.util.PromptQuoting;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * What the model may use in one scheduled run. All of it only reads, and the user is the action's owner: no argument can name
 * another. What comes back is quoted, because emails and web pages are untrusted.
 */
class ScheduledRunTools {
    private static final Logger log = LoggerFactory.getLogger(ScheduledRunTools.class);

    static final int MAX_CALLS = 20;
    private static final int MAX_EMAILS = 25;
    private static final int DEFAULT_EMAILS = 15;
    private static final int WEB_RESULTS = 6;
    private static final int MAX_TEXT_CHARACTERS = 12_000;

    private static final String FAILED = "That didn't work. Say in the reply that this part couldn't be read.";
    private static final String RECONNECT = "Google isn't connected any more. Tell the user that Gmail couldn't be read, and to reconnect "
            + "Google in Settings, under Connections.";
    private static final String ENOUGH = "That was the last tool call allowed. Answer now with what you have.";

    private final UUID userId;
    private final ZoneId zone;
    private final NewsSearchClient searchClient;
    private final GmailReader gmailReader;
    private final GoogleCalendarService calendarService;
    private final GoogleTasksService tasksService;
    private final String instructions;
    private final Set<String> foundPages = new HashSet<>();
    private int calls;

    ScheduledRunTools(ScheduledAction action, ZoneId zone, NewsSearchClient searchClient, GmailReader gmailReader,
                      GoogleCalendarService calendarService, GoogleTasksService tasksService) {
        this.userId = action.getUserId();
        this.instructions = action.getInstructions();
        this.zone = zone;
        this.searchClient = searchClient;
        this.gmailReader = gmailReader;
        this.calendarService = calendarService;
        this.tasksService = tasksService;
    }

    /** Only what the owner may use. */
    List<ToolCallback> callbacks(boolean web, boolean gmail, boolean calendar, boolean tasks) {
        List<ToolCallback> callbacks = new ArrayList<>();

        if (web) {
            callbacks.addAll(List.of(ToolCallbacks.from(new Web())));
        }

        if (gmail) {
            callbacks.addAll(List.of(ToolCallbacks.from(new Gmail())));
        }

        if (calendar) {
            callbacks.addAll(List.of(ToolCallbacks.from(new Calendar())));
        }

        if (tasks) {
            callbacks.addAll(List.of(ToolCallbacks.from(new Tasks())));
        }

        return callbacks;
    }

    class Web {
        @Tool(name = "web_search", description = "Searches the web and returns titles, addresses and short extracts.")
        public String webSearch(@ToolParam(description = "The search query.") String query) {
            return run("web_search", () -> searchClient.searchWeb(query, WEB_RESULTS).stream()
                    .peek(result -> foundPages.add(result.url()))
                    .map(result -> "title=" + PromptQuoting.quote(result.title()) + " url=" + PromptQuoting.quote(result.url())
                            + " text=" + quoted(result.content()))
                    .collect(Collectors.joining("\n")));
        }

        @Tool(name = "read_web_page", description = "Reads the text of one web page that web_search returned or the request names.")
        public String readWebPage(@ToolParam(description = "The page's address, exactly as web_search returned it.") String url) {
            //An email could otherwise have its contents sent out in an address of its choosing.
            if (url == null || !foundPages.contains(url) && !instructions.contains(url)) {
                return "Only a page that web_search returned, or that the request names, can be read.";
            }

            return run("read_web_page", () -> searchClient.extract(List.of(url)).values().stream()
                    .findFirst().map(ScheduledRunTools::quoted).orElse(""));
        }
    }

    class Gmail {
        @Tool(name = "search_gmail", description = "Searches the user's Gmail with Gmail's own search syntax, newest first, for example "
                + "'in:inbox is:unread newer_than:1d', 'from:shop.com' or 'subject:invoice'. Returns each email's id, sender, subject, time and "
                + "a short extract.")
        public String searchGmail(@ToolParam(description = "The Gmail search.") String query,
                                  @ToolParam(required = false, description = "How many emails to return: 15 if left out, at most 25.") Integer maxResults) {
            int limit = maxResults == null ? DEFAULT_EMAILS : Math.clamp(maxResults, 1, MAX_EMAILS);

            return run("search_gmail", () -> gmailReader.search(userId, query, limit).stream()
                    .map(this::line)
                    .collect(Collectors.joining("\n")));
        }

        @Tool(name = "read_gmail_message", description = "Reads one email in full.")
        public String readGmailMessage(@ToolParam(description = "The email's id, from search_gmail.") String id) {
            return run("read_gmail_message", () -> line(gmailReader.read(userId, id)));
        }

        private String line(Email email) {
            return "id=" + email.id() + " from=" + PromptQuoting.quote(email.from()) + " subject=" + PromptQuoting.quote(email.subject())
                    + " received=" + (email.received() == null ? "unknown" : ActionSchedule.describe(email.received().atZone(zone), zone))
                    + " text=" + quoted(email.text());
        }
    }

    class Calendar {
        @Tool(name = "list_calendar_events", description = "Lists events on the user's Google calendar with their times, places and guests. Without dates "
                + "it covers the next 7 days.")
        public String listCalendarEvents(@ToolParam(required = false, description = "The first day, as 2027-01-15.") String from,
                                         @ToolParam(required = false, description = "The last day, included. Leave it out for the first day alone.") String to) {
            return run("list_calendar_events", () -> GoogleUserApi.explained("list_calendar_events",
                    () -> calendarService.describe(userId, zone, from, to, null)));
        }
    }

    class Tasks {
        @Tool(name = "list_google_tasks", description = "Lists the user's unfinished Google Tasks and the days they are due.")
        public String listGoogleTasks() {
            return run("list_google_tasks", () -> GoogleUserApi.explained("list_google_tasks", () -> tasksService.describe(userId)));
        }
    }

    private String run(String tool, Supplier<String> call) {
        if (++calls > MAX_CALLS) {
            return ENOUGH;
        }

        try {
            return StringUtils.defaultIfBlank(call.get(), "Nothing was found.");
        } catch (GoogleTokenException exception) {
            log.warn("{} had no Google token in a scheduled run ({})", tool, exception.isRetriable() ? "retriable" : "reconnect");

            return exception.isRetriable() ? FAILED : RECONNECT;
        } catch (RuntimeException exception) {
            log.warn("{} failed in a scheduled run ({})", tool, exception.getClass().getSimpleName());

            return FAILED;
        }
    }

    private static String quoted(String text) {
        return PromptQuoting.quote(StringUtils.truncate(StringUtils.defaultString(text), MAX_TEXT_CHARACTERS));
    }
}
