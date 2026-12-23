package com.solesonic.service.a2a;

import com.solesonic.config.a2a.A2AAgentRegistry;
import com.solesonic.model.a2a.A2AHandoff;
import com.solesonic.model.a2a.RegisteredAgent;
import com.solesonic.service.flags.FeatureFlag;
import com.solesonic.service.flags.FlaggedCommands;
import com.solesonic.service.flags.OverrideFeatureFlags;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class A2AHandoffServiceTest {

    private final UUID chatId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();

    @Mock
    private A2AAgentService a2aAgentService;

    @Mock
    private A2AStickyAgentService a2aStickyAgentService;

    @Mock
    private A2AAgentRegistry agentRegistry;

    private A2AHandoffService service(boolean jiraFlag) {
        return new A2AHandoffService(a2aAgentService, a2aStickyAgentService, agentRegistry,
                new FlaggedCommands(new OverrideFeatureFlags(Map.of(FeatureFlag.JIRA_EXPERT, jiraFlag))), Set.of("jira"), "experts");
    }

    @BeforeEach
    void setUp() {
        lenient().when(agentRegistry.agent("jira")).thenReturn(Optional.of(mock(RegisteredAgent.class)));
        lenient().when(a2aStickyAgentService.activate(any(), anyString())).thenReturn(Mono.empty());
        lenient().when(a2aStickyAgentService.deactivate(any())).thenReturn(Mono.empty());
        lenient().when(a2aStickyAgentService.deactivateTask(any())).thenReturn(Mono.empty());
    }

    /** The agent service mock answers `reply` and reports `handoff`, as a delegated turn would. */
    @SuppressWarnings("unchecked")
    private void agentAnswers(String agent, String reply, A2AHandoff handoff) {
        when(a2aAgentService.delegate(eq(chatId), eq(agent), anyString(), any(), any(), any())).thenAnswer(call -> {
            if (handoff != null) {
                ((Consumer<A2AHandoff>) call.getArgument(5)).accept(handoff);
            }
            return Flux.just(reply);
        });
    }

    @Test
    void theOrchestratorsTransferPinsTheChatAndSendsTheMessageToTheTarget() {
        agentAnswers("experts", "", new A2AHandoff(A2AHandoff.TRANSFER, "jira", "Make a story", null));
        agentAnswers("jira", "Here's the draft", null);

        StepVerifier.create(service(true).delegate(chatId, userId, "experts", "Make a story", "token", Map.of(), Flux::empty))
                .expectNext("", "Here's the draft")
                .verifyComplete();

        verify(a2aStickyAgentService).activate(chatId, "jira");
        verify(a2aAgentService).delegate(eq(chatId), eq("jira"), eq("Make a story"), eq("token"), eq(Map.of()), any());
    }

    @Test
    void aTransferFromAnyOtherAgentOrToAnUnflaggedTargetIsRefused() {
        StepVerifier.create(service(true).after(chatId, userId, "news",
                        new A2AHandoff(A2AHandoff.TRANSFER, "jira", "x", null), "token", Flux::empty))
                .expectNext("I couldn't hand this over to the jira expert right now.")
                .verifyComplete();
        StepVerifier.create(service(false).after(chatId, userId, "experts",
                        new A2AHandoff(A2AHandoff.TRANSFER, "jira", "x", null), "token", Flux::empty))
                .expectNextCount(1)
                .verifyComplete();
        StepVerifier.create(service(true).after(chatId, userId, "experts",
                        new A2AHandoff(A2AHandoff.TRANSFER, "admin", "x", null), "token", Flux::empty))
                .expectNextCount(1)
                .verifyComplete();

        verify(a2aStickyAgentService, never()).activate(any(), anyString());
    }

    @Test
    void aReleaseUnpinsTheChatAndAnswersOnTheDefaultRoute() {
        agentAnswers("jira", "", new A2AHandoff(A2AHandoff.RELEASE, null, null, "moved on"));

        StepVerifier.create(service(true).delegate(chatId, userId, "jira", "What's the weather?", "token", Map.of(),
                        () -> Flux.just("Sunny")))
                .expectNext("", "Sunny")
                .verifyComplete();

        verify(a2aStickyAgentService).deactivate(chatId);
        verify(a2aStickyAgentService).deactivateTask(chatId);
    }

    @Test
    void withoutAHandoffNothingFollows() {
        agentAnswers("jira", "Created PROJ-57", null);

        StepVerifier.create(service(true).delegate(chatId, userId, "jira", "approve", "token", Map.of(), () -> Flux.just("never")))
                .expectNext("Created PROJ-57")
                .verifyComplete();
    }

    @Test
    void aTransferCarriesTheTargetsOwnMetadataAndTheOrchestratorNeverGetsIt() {
        agentAnswers("experts", "", new A2AHandoff(A2AHandoff.TRANSFER, "jira", "Attach it to IB-42", null));
        agentAnswers("jira", "Attach?", null);
        Map<String, Object> files = Map.of("solesonic/attachments", java.util.List.of(Map.of("id", "f-1")));

        StepVerifier.create(service(true).delegate(chatId, userId, "experts", "Attach it to IB-42", "token",
                        Map.of("solesonic/handoff", true), target -> target.equals("jira") ? files : Map.of(), Flux::empty))
                .expectNext("", "Attach?")
                .verifyComplete();

        verify(a2aAgentService).delegate(eq(chatId), eq("experts"), anyString(), any(), eq(Map.of("solesonic/handoff", true)), any());
        verify(a2aAgentService).delegate(eq(chatId), eq("jira"), anyString(), any(), eq(files), any());
    }
}
