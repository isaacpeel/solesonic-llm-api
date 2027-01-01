package com.solesonic.service.chat.events;

import com.solesonic.model.chat.ActivitySnapshot;
import com.solesonic.service.chat.TurnToolCalls;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ActivityCardsTest {
    private static final UUID CHAT_ID = UUID.randomUUID();

    private record Content(String from) {
    }

    private final SideChannelPublisher publisher = mock();
    private final TurnToolCalls turnToolCalls = new TurnToolCalls();
    private final ActivityCards activityCards = new ActivityCards(publisher, turnToolCalls, JsonMapper.builder().build());

    @Test
    void sendsTheCardAndKeepsItForTheTurnsMessage() {
        when(publisher.publish(any(), any(), any())).thenReturn(Mono.just(1L));

        activityCards.show(CHAT_ID, "calendar", new Content("2027-01-15"));

        List<ActivitySnapshot> kept = turnToolCalls.takeActivities(CHAT_ID);
        assertThat(kept).hasSize(1);
        assertThat(kept.getFirst().activityType()).isEqualTo("calendar");
        assertThat(kept.getFirst().content()).isEqualTo(Map.of("from", "2027-01-15"));
        verify(publisher).publish(eq(CHAT_ID), eq("activity"), eq(kept.getFirst()));
        assertThat(turnToolCalls.takeActivities(CHAT_ID)).isEmpty();
    }

    @Test
    void aCardThatCantBeSentIsStillKept() {
        when(publisher.publish(any(), any(), any())).thenReturn(Mono.error(new IllegalStateException("redis down")));

        activityCards.show(CHAT_ID, "calendar", new Content("2027-01-15"));

        assertThat(turnToolCalls.takeActivities(CHAT_ID)).hasSize(1);
    }

    @Test
    void withoutWaiting_theCardIsSentAndKeptToo() {
        when(publisher.publish(any(), any(), any())).thenReturn(Mono.just(1L), Mono.error(new IllegalStateException("redis down")));

        activityCards.showWithoutWaiting(CHAT_ID, "schedule", new Content("2027-01-15"));
        activityCards.showWithoutWaiting(CHAT_ID, "schedule", new Content("2027-01-16"));

        assertThat(turnToolCalls.takeActivities(CHAT_ID)).hasSize(2);
    }

    @Test
    void aClearedTurnLeavesNothingForTheNext() {
        turnToolCalls.recordActivity(CHAT_ID, new ActivitySnapshot("a1", "calendar", Map.of()));
        turnToolCalls.clear(CHAT_ID);

        assertThat(turnToolCalls.takeActivities(CHAT_ID)).isEmpty();
    }
}
