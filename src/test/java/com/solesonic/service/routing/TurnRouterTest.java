package com.solesonic.service.routing;

import com.solesonic.config.a2a.A2AAgentRegistry;
import com.solesonic.model.a2a.RegisteredAgent;
import com.solesonic.model.prompt.AgentSlashCommand;
import com.solesonic.model.prompt.ModelSlashCommand;
import com.solesonic.model.prompt.SlashCommand;
import com.solesonic.service.a2a.OpenTasks;
import com.solesonic.service.a2a.OpenTasks.OpenTask;
import com.solesonic.service.chat.ChatMessageService;
import com.solesonic.service.routing.RouteDecision.ChatModel;
import com.solesonic.service.routing.RouteDecision.Command;
import com.solesonic.service.routing.RouteDecision.Expert;
import com.solesonic.service.routing.RouteDecision.Reason;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springaicommunity.typesafe.question.Noul;
import reactor.core.publisher.Mono;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TurnRouterTest {

    private static final UUID CHAT_ID = UUID.randomUUID();
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID MODEL_FILE = UUID.randomUUID();

    @Mock
    private A2AAgentRegistry agentRegistry;

    @Mock
    private IntentClassifier intentClassifier;

    @Mock
    private OpenTasks openTasks;

    @Mock
    private ChatMessageService chatMessageService;

    private TurnRouter turnRouter;

    /** An expert with one intent named after it, at 0.5; "model3d" also takes a certain file. */
    private record FakeExpert(String agentName) implements ExpertRoute {

        @Override
        public List<Intent> intents(RoutingTurn turn) {
            return List.of(Intent.match(agentName, Noul.of("Is it?"), 0.5));
        }

        @Override
        public boolean claims(RoutingTurn turn) {
            return agentName.equals("model3d") && turn.attachmentIds().contains(MODEL_FILE);
        }

        @Override
        public Map<String, Object> context(RoutingTurn turn) {
            return Map.of("for", agentName);
        }
    }

    @BeforeEach
    void setUp() {
        turnRouter = new TurnRouter(List.of(new FakeExpert("jira"), new FakeExpert("github"), new FakeExpert("model3d")), agentRegistry,
                intentClassifier, openTasks, chatMessageService);

        lenient().when(agentRegistry.agent(anyString())).thenReturn(Optional.of(mock(RegisteredAgent.class)));
        lenient().when(openTasks.of(CHAT_ID)).thenReturn(Mono.just(Optional.empty()));
        lenient().when(openTasks.lastAgent(CHAT_ID)).thenReturn(Mono.just(Optional.empty()));
    }

    private static RoutingTurn turn(String message) {
        return new RoutingTurn(CHAT_ID, USER_ID, message, Set.of(), null, false);
    }

    private RouteDecision route(String message, Map<String, Double> answers) {
        when(intentClassifier.classify(any(), any())).thenReturn(answers);
        return turnRouter.route(turn(message));
    }

    // --- rules, which never ask the decision model

    @Test
    void aCommandNamesWhoAnswersEvenWhileAnotherAgentWaits() {
        SlashCommand news = new AgentSlashCommand("news", "news", "News");
        SlashCommand model = new ModelSlashCommand();

        assertThat(turnRouter.route(new RoutingTurn(CHAT_ID, USER_ID, "today", Set.of(), news, false))).isEqualTo(new Expert("news", Reason.COMMAND));
        assertThat(turnRouter.route(new RoutingTurn(CHAT_ID, USER_ID, "x", Set.of(), model, false))).isEqualTo(new Command(model));
        verifyNoInteractions(intentClassifier, openTasks);
    }

    @Test
    void aSharedConversationStaysWithTheChatModel() {
        assertThat(turnRouter.route(new RoutingTurn(CHAT_ID, USER_ID, "close IB-1", Set.of(), null, true))).isEqualTo(new ChatModel(false));
        verifyNoInteractions(intentClassifier, openTasks);
    }

    @Test
    void anAgentThatWaitsForTheUserGetsTheMessageWhateverItSays() {
        when(openTasks.of(CHAT_ID)).thenReturn(Mono.just(Optional.of(new OpenTask("jira", "task-1"))));

        assertThat(turnRouter.route(turn("just admins"))).isEqualTo(new Expert("jira", Reason.OPEN_TASK));
        assertThat(turnRouter.route(turn("merge #12"))).isEqualTo(new Expert("jira", Reason.OPEN_TASK));
        verifyNoInteractions(intentClassifier);
    }

    @Test
    void aReminderIsTheChatModelsEvenWhileAnAgentWaits() {
        lenient().when(openTasks.of(CHAT_ID)).thenReturn(Mono.just(Optional.of(new OpenTask("jira", "task-1"))));

        assertThat(turnRouter.route(turn("Remind me to close the Jira ticket tomorrow"))).isEqualTo(new ChatModel(false));
    }

    @Test
    void theUsersOwnCalendarIsTheChatModels() {
        assertThat(turnRouter.route(turn("What's on my calendar today?"))).isEqualTo(new ChatModel(false));
        verifyNoInteractions(intentClassifier);
    }

    // --- intents

    @Test
    void theBestIntentWins() {
        assertThat(route("merge #12 and close IB-4", Map.of("jira", 0.6, "github", 0.8))).isEqualTo(new Expert("github", Reason.INTENT));
    }

    @Test
    void withoutAnExpertTheChatModelAnswersWithTheHintIfTheMessageNeedsOne() {
        assertThat(route("who won last night?", Map.of("jira", 0.1, "experts", 0.65))).isEqualTo(new ChatModel(true));
        assertThat(route("write a haiku", Map.of("jira", 0.1, "experts", 0.64))).isEqualTo(new ChatModel(false));
        assertThat(route("hello", Map.of())).isEqualTo(new ChatModel(false));
    }

    @Test
    @SuppressWarnings("unchecked")
    void everythingIsAskedAtOnceButNothingAboutAnAgentThatIsNotRegistered() {
        when(agentRegistry.agent("github")).thenReturn(Optional.empty());
        route("hello", Map.of());

        ArgumentCaptor<Collection<Intent>> asked = ArgumentCaptor.forClass(Collection.class);
        verify(intentClassifier).classify(any(), asked.capture());
        assertThat(asked.getValue()).extracting(Intent::id).containsExactlyInAnyOrder("experts", "jira", "model3d");
    }

    // --- going on with the last expert

    @Test
    void aFollowUpToAFinishedJobGoesBackToTheExpertThatDidIt() {
        when(openTasks.lastAgent(CHAT_ID)).thenReturn(Mono.just(Optional.of("cooking")));
        when(chatMessageService.lastReply(CHAT_ID)).thenReturn(Optional.of("Here is a chili for 4."));

        assertThat(route("can I make it without beans?", Map.of("continuing", 0.8, "jira", 0.1))).isEqualTo(new Expert("cooking", Reason.CONTINUING));
        assertThat(route("what's the weather?", Map.of("continuing", 0.1))).isEqualTo(new ChatModel(false));
    }

    @Test
    void anotherExpertTakesOverWhenTheMessageIsClearlyItsOwn() {
        when(openTasks.lastAgent(CHAT_ID)).thenReturn(Mono.just(Optional.of("jira")));
        when(chatMessageService.lastReply(CHAT_ID)).thenReturn(Optional.of("Issues 1-3 of 3"));

        assertThat(route("any open PRs?", Map.of("continuing", 0.77, "github", 0.95))).isEqualTo(new Expert("github", Reason.INTENT));
        assertThat(route("add a comment", Map.of("continuing", 0.77, "github", 0.6))).isEqualTo(new Expert("jira", Reason.CONTINUING));
    }

    // --- files

    @Test
    void aFileOnlyOneExpertTakesGoesToItUnlessTheMessageIsAnothers() {
        RoutingTurn wordless = new RoutingTurn(CHAT_ID, USER_ID, "", Set.of(MODEL_FILE), null, false);
        assertThat(turnRouter.route(wordless)).isEqualTo(new Expert("model3d", Reason.CLAIM));
        verifyNoInteractions(intentClassifier);

        when(intentClassifier.classify(any(), any())).thenReturn(Map.of("jira", 0.9));
        assertThat(turnRouter.route(new RoutingTurn(CHAT_ID, USER_ID, "attach this to IB-3", Set.of(MODEL_FILE), null, false)))
                .isEqualTo(new Expert("jira", Reason.INTENT));
    }

    // --- what follows

    @Test
    @SuppressWarnings("unchecked")
    void aMessageHandedBackIsOnlyAskedAboutTheHint() {
        when(intentClassifier.classify(any(), any())).thenReturn(Map.of("experts", 0.9, "github", 0.9));

        assertThat(turnRouter.handedBack(turn("who won last night?"))).isEqualTo(new ChatModel(true));

        ArgumentCaptor<Collection<Intent>> asked = ArgumentCaptor.forClass(Collection.class);
        verify(intentClassifier).classify(any(), asked.capture());
        assertThat(asked.getValue()).extracting(Intent::id).containsExactly("experts");
    }

    @Test
    void anAgentIsToldWhatItsOwnRouteSaysAndAnyOtherNothing() {
        assertThat(turnRouter.context("jira", turn("x"))).isEqualTo(Map.of("for", "jira"));
        assertThat(turnRouter.context("news", turn("x"))).isEmpty();
    }
}
