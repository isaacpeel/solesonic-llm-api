package com.solesonic.service.scheduled;

import com.solesonic.model.chat.ElicitationEvent;
import com.solesonic.model.scheduled.ActionRepeat;
import com.solesonic.model.scheduled.ScheduledAction;
import com.solesonic.service.approval.ApprovalCards;
import com.solesonic.service.chat.events.ElicitationService;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ScheduledActionApprovalTest {
    private static final UUID CHAT_ID = UUID.randomUUID();
    private static final UUID ELICITATION_ID = UUID.randomUUID();

    @Mock
    private ElicitationService elicitationService;

    private ScheduledActionApproval approval;

    @BeforeEach
    void setUp() {
        approval = new ScheduledActionApproval(new ApprovalCards(elicitationService, Clock.systemUTC(), 600));
        when(elicitationService.prepareElicitation(CHAT_ID)).thenReturn(new ElicitationService.ElicitationHandle(ELICITATION_ID));
    }

    @Test
    void approvingTheCardThatWasShownIsAYes() {
        ArgumentCaptor<ElicitationEvent> card = ArgumentCaptor.captor();
        when(elicitationService.awaitResultAsync(CHAT_ID, ELICITATION_ID)).thenAnswer(_ -> {
            verify(elicitationService).emitElicitation(eq(CHAT_ID), eq(ELICITATION_ID), card.capture());

            return Mono.just(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("decision", "approve", "interruptId", interrupt(card).get("id"))));
        });

        assertThat(approval.approved(CHAT_ID, draft(), ZoneOffset.UTC)).isTrue();
        assertThat(interrupt(card).toString()).contains("Summarize my email", "Every day", "December 31, 2026 at 7:00 AM");
        assertThat(card.getValue().requestedProperties()).containsOnlyKeys("decision", "interruptId");
    }

    @Test
    void anotherCardsApprovalIsANo() {
        answers(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("decision", "approve", "interruptId", "int_other")));

        assertThat(approval.approved(CHAT_ID, draft(), ZoneOffset.UTC)).isFalse();
    }

    @Test
    void aTimeoutIsANo() {
        answers(new ElicitResult(ElicitResult.Action.DECLINE, null));

        assertThat(approval.approved(CHAT_ID, draft(), ZoneOffset.UTC)).isFalse();
    }

    private void answers(ElicitResult answer) {
        when(elicitationService.awaitResultAsync(CHAT_ID, ELICITATION_ID)).thenReturn(Mono.just(answer));
    }

    private static Map<?, ?> interrupt(ArgumentCaptor<ElicitationEvent> card) {
        return (Map<?, ?>) card.getValue().meta().get("solesonic/interrupt");
    }

    private static ScheduledAction draft() {
        ScheduledAction draft = new ScheduledAction();
        draft.setTitle("Email summary");
        draft.setInstructions("Summarize my email");
        draft.setRepeats(ActionRepeat.DAILY);
        draft.setNextRunAt(ZonedDateTime.parse("2026-12-31T07:00:00Z"));

        return draft;
    }
}
