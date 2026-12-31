package com.solesonic.service.routing;

import com.solesonic.model.a2a.A2AHandoff;
import com.solesonic.model.a2a.A2AModel3dOrder;
import com.solesonic.service.a2a.A2AAgentService;
import com.solesonic.service.a2a.OpenTasks;
import com.solesonic.service.model3d.Model3dOrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ExpertDelegationTest {

    private static final Map<String, Object> CONTEXT = Map.of("solesonic/conversation", List.of());
    private static final A2AModel3dOrder ORDER = new A2AModel3dOrder(Map.of("pieces", List.of(Map.of("name", "Cube", "prompt", "A 20 mm cube"))),
            List.of(), null);

    private final UUID chatId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();

    @Mock
    private A2AAgentService a2aAgentService;

    @Mock
    private OpenTasks openTasks;

    @Mock
    private Model3dOrderService model3dOrderService;

    @BeforeEach
    void setUp() {
        lenient().when(openTasks.answeredBy(any(), anyString())).thenReturn(Mono.empty());
        lenient().when(openTasks.answeredByChatModel(any())).thenReturn(Mono.empty());
    }

    /** The agent answers {@code reply} and reports {@code handoff}, as a delegated turn does. */
    @SuppressWarnings("unchecked")
    private Flux<String> delegated(String agent, String reply, A2AHandoff handoff, Supplier<Flux<String>> chatModel) {
        when(a2aAgentService.delegate(eq(chatId), eq(agent), anyString(), any(), any(), any())).thenAnswer(call -> {
            if (handoff != null) {
                ((Consumer<A2AHandoff>) call.getArgument(5)).accept(handoff);
            }
            return Flux.just(reply);
        });

        return new ExpertDelegation(a2aAgentService, openTasks, model3dOrderService)
                .delegate(chatId, userId, agent, "the message", "token", CONTEXT, chatModel);
    }

    @Test
    void theAgentGetsTheMessageWithItsContextAndIsNotedAsTheLastToAnswer() {
        StepVerifier.create(delegated("jira", "Created IB-57", null, () -> Flux.just("never")))
                .expectNext("Created IB-57")
                .verifyComplete();

        verify(a2aAgentService).delegate(eq(chatId), eq("jira"), eq("the message"), eq("token"), eq(CONTEXT), any());
        verify(openTasks).answeredBy(chatId, "jira");
    }

    @Test
    void aMessageHandedBackIsAnsweredByTheChatModelAndTheAgentsTaskIsLeftAlone() {
        StepVerifier.create(delegated("jira", "", A2AHandoff.release("moved on"), () -> Flux.just("Sunny")))
                .expectNext("", "Sunny")
                .verifyComplete();

        verify(openTasks).answeredByChatModel(chatId);
        verify(openTasks, never()).close(any(), anyString());
        verify(openTasks, never()).forget(any());
    }

    @Test
    void anApprovedModelIsStartedForTheChatsOwner() {
        when(model3dOrderService.start(chatId, userId, ORDER)).thenReturn(new Model3dOrderService.Result(true, "Started"));

        StepVerifier.create(delegated("model3d", "", A2AHandoff.order(ORDER), Flux::empty)).expectNext("", "Started").verifyComplete();
    }

    @Test
    void onlyThe3dPrintingExpertMayOrderOne() {
        StepVerifier.create(delegated("news", "", A2AHandoff.order(ORDER), Flux::empty))
                .expectNext("", ExpertDelegation.NO_3D_MODEL)
                .verifyComplete();

        verifyNoInteractions(model3dOrderService);
    }

    @Test
    void failingToNoteWhoAnswersDoesNotFailTheTurn() {
        when(openTasks.answeredBy(any(), anyString())).thenReturn(Mono.error(new IllegalStateException("redis down")));

        StepVerifier.create(delegated("jira", "ok", null, Flux::empty)).expectNext("ok").verifyComplete();
    }
}
