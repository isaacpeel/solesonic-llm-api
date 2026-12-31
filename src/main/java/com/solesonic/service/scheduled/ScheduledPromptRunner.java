package com.solesonic.service.scheduled;

import com.solesonic.model.address.Address;
import com.solesonic.model.scheduled.ScheduledAction;
import com.solesonic.service.address.AddressService;
import com.solesonic.service.agentupdate.AgentMarkdownSanitizer;
import com.solesonic.service.google.GmailReader;
import com.solesonic.service.google.GoogleAccess;
import com.solesonic.service.google.GoogleCalendarService;
import com.solesonic.service.google.GoogleTasksService;
import com.solesonic.service.interest.NewsSearchClient;
import com.solesonic.service.llm.UserLlmKeyService;
import com.solesonic.service.user.UserPreferencesService;
import org.apache.commons.lang3.StringUtils;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.solesonic.config.openai.MemoryOpenAiConfig.MEMORY_CHAT_MODEL;

/**
 * Runs one scheduled prompt with nobody there, on its owner's model key, and returns the answer. It uses the background model, so
 * live chats keep priority.
 */
@Component
public class ScheduledPromptRunner {
    private final ChatClient chatClient;
    private final NewsSearchClient searchClient;
    private final GmailReader gmailReader;
    private final GoogleCalendarService calendarService;
    private final GoogleTasksService tasksService;
    private final GoogleAccess googleAccess;
    private final UserPreferencesService userPreferencesService;
    private final UserLlmKeyService userLlmKeyService;
    private final Clock clock;
    private final Resource promptResource;
    private final String agentName;

    public ScheduledPromptRunner(@Qualifier(MEMORY_CHAT_MODEL) ChatModel chatModel,
                                 NewsSearchClient searchClient,
                                 GmailReader gmailReader,
                                 GoogleCalendarService calendarService,
                                 GoogleTasksService tasksService,
                                 GoogleAccess googleAccess,
                                 UserPreferencesService userPreferencesService,
                                 UserLlmKeyService userLlmKeyService,
                                 Clock clock,
                                 @Value("classpath:prompts/scheduled-action-prompt.st") Resource promptResource,
                                 @Value("${solesonic.llm.bot.name}") String agentName) {
        this.chatClient = ChatClient.create(chatModel);
        this.searchClient = searchClient;
        this.gmailReader = gmailReader;
        this.calendarService = calendarService;
        this.tasksService = tasksService;
        this.googleAccess = googleAccess;
        this.userPreferencesService = userPreferencesService;
        this.userLlmKeyService = userLlmKeyService;
        this.clock = clock;
        this.promptResource = promptResource;
        this.agentName = agentName;
    }

    /** @throws RuntimeException when the model didn't answer; the run is tried again */
    public String run(ScheduledAction action) {
        UUID userId = action.getUserId();
        ZoneId zone = userPreferencesService.getZone(userId);
        boolean web = action.isWebAllowed();
        boolean gmail = action.isGmailAllowed() && userPreferencesService.get(userId).isGoogleAuthentication();
        boolean calendar = googleAccess.calendar(userId);
        boolean tasks = googleAccess.tasks(userId);
        List<ToolCallback> tools = new ScheduledRunTools(action, zone, searchClient, gmailReader, calendarService, tasksService)
                .callbacks(web, gmail, calendar, tasks);

        Address address = userPreferencesService.getAddress(userId);
        String system = PromptTemplate.builder()
                .resource(promptResource)
                .variables(Map.of(
                        "agentName", agentName,
                        "capabilities", capabilities(web, gmail, calendar, tasks),
                        "currentDateTime", ActionSchedule.describe(ZonedDateTime.now(clock), zone),
                        "userAddress", address == null ? AddressService.TEMPLATE_ADDRESS_NOT_FOUND : address.toString()))
                .build()
                .create()
                .getContents();

        String answer = userLlmKeyService.asUser(userId, () -> chatClient.prompt()
                .system(system)
                .user(action.getInstructions())
                .toolCallbacks(tools)
                .call()
                .content());

        String clean = AgentMarkdownSanitizer.markdown(answer);

        if (StringUtils.isBlank(clean)) {
            throw new IllegalStateException("The model answered with nothing");
        }

        return clean;
    }

    private static String capabilities(boolean web, boolean gmail, boolean calendar, boolean tasks) {
        List<String> can = new ArrayList<>();
        List<String> cannot = new ArrayList<>();
        (web ? can : cannot).add("the web");
        (gmail ? can : cannot).add("the user's Gmail");
        (calendar ? can : cannot).add("the user's Google Calendar");
        (tasks ? can : cannot).add("the user's Google Tasks");

        return (can.isEmpty() ? "you have no tools this time." : String.join(", ", can) + ".")
                + (cannot.isEmpty() ? "" : " You can't read " + String.join(", ", cannot) + ".")
                + (gmail && calendar && tasks ? "" : " If the request needs a Google one you can't read, tell the user to reconnect Google in Settings, "
                + "under Connections.");
    }
}
