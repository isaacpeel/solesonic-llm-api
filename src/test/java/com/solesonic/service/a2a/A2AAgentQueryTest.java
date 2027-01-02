package com.solesonic.service.a2a;

import com.solesonic.config.a2a.A2AClientProperties;
import com.solesonic.model.a2a.A2AResponseMetadataExtension;
import com.solesonic.model.a2a.AgentAnswer.Outcome;
import com.solesonic.model.chat.ModelCallMetadata;
import org.a2aproject.sdk.client.TaskEvent;
import org.a2aproject.sdk.client.TaskUpdateEvent;
import com.solesonic.service.chat.events.ActivityCards;
import org.a2aproject.sdk.spec.Artifact;
import org.a2aproject.sdk.spec.DataPart;
import org.a2aproject.sdk.spec.Task;
import org.a2aproject.sdk.spec.TaskArtifactUpdateEvent;
import org.a2aproject.sdk.spec.TaskState;
import org.a2aproject.sdk.spec.TaskStatus;
import org.a2aproject.sdk.spec.TaskStatusUpdateEvent;
import org.a2aproject.sdk.spec.TextPart;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

class A2AAgentQueryTest {

    private final List<String> received = new ArrayList<>();
    private final ActivityCards activityCards = mock();
    private final A2AAgentQuery query = new A2AAgentQuery(null, null, null,
            new A2AClientProperties(true, 60, new A2AClientProperties.Litellm("https://gateway.test", "key"), null), null, null,
            JsonMapper.builder().build(), null, activityCards);
    private final UUID chatId = UUID.randomUUID();
    private final A2AAgentQuery.Collector collector = query.new Collector(chatId, received::add);

    private static Artifact artifact(String text) {
        return Artifact.builder().artifactId("answer").parts(new TextPart(text)).build();
    }

    private static Task task(TaskState state, List<Artifact> artifacts) {
        return Task.builder().id("task-1").contextId("context-1").status(new TaskStatus(state)).artifacts(artifacts).build();
    }

    private void piece(String text, boolean append) {
        collector.accept(new TaskUpdateEvent(task(TaskState.TASK_STATE_WORKING, List.of()),
                new TaskArtifactUpdateEvent("task-1", artifact(text), "context-1", append, false, null)));
    }

    @Test
    void textIsPassedOnOnceAsItArrivesEvenWhenTheFinalTaskRepeatsIt() throws Exception {
        piece("Celtics ", false);
        piece("won.", true);
        collector.accept(new TaskEvent(task(TaskState.TASK_STATE_COMPLETED, List.of(artifact("Celtics won.")))));

        assertThat(received).containsExactly("Celtics ", "won.");
        assertThat(collector.result.get().outcome()).isEqualTo(Outcome.ANSWERED);
        assertThat(collector.result.get().text()).isEqualTo("Celtics won.");
    }

    @Test
    void theModelCallsReportedWithTheFinalStatusComeWithTheAnswer() throws Exception {
        piece("Celtics won.", false);
        Map<String, Object> metadata = Map.of(A2AResponseMetadataExtension.METADATA_KEY, Map.of("calls", List.of(
                Map.of("model", "large", "totalTokens", 40.0),
                Map.of("model", "large", "tokensPerSecond", 40.6))));
        collector.accept(new TaskUpdateEvent(task(TaskState.TASK_STATE_WORKING, List.of()),
                new TaskStatusUpdateEvent("task-1", new TaskStatus(TaskState.TASK_STATE_COMPLETED), "context-1", metadata)));

        assertThat(collector.result.get().modelCalls())
                .extracting(ModelCallMetadata::tokensPerSecond)
                .containsExactly(null, 40.6);
    }

    @Test
    void anAgentsCardIsShownOnceAndComesWithTheAnswer() throws Exception {
        Map<String, Object> content = Map.of("title", "Celtics at Jazz");
        Artifact card = Artifact.builder().artifactId("activity-1").name("activity")
                .parts(new DataPart(Map.of("activity", Map.of("activityType", "box-score", "content", content)))).build();

        collector.accept(new TaskUpdateEvent(task(TaskState.TASK_STATE_WORKING, List.of()),
                new TaskArtifactUpdateEvent("task-1", card, "context-1", false, true, null)));
        collector.accept(new TaskEvent(task(TaskState.TASK_STATE_COMPLETED, List.of(card))));

        verify(activityCards).showWithoutWaiting(chatId, "box-score", content);
        verifyNoMoreInteractions(activityCards);
        assertThat(collector.result.get().text()).isEmpty();
        assertThat(collector.result.get().cards()).containsExactly("{\"title\":\"Celtics at Jazz\"}");
        assertThat(received).isEmpty();
    }

    @Test
    void anAnswerWithoutReportedCallsHasNone() throws Exception {
        collector.accept(new TaskEvent(task(TaskState.TASK_STATE_COMPLETED, List.of(artifact("Celtics won.")))));

        assertThat(collector.result.get().modelCalls()).isEmpty();
    }
}
