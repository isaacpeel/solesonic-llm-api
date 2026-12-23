package com.solesonic.service.a2a;

import com.solesonic.config.a2a.A2AClientProperties;
import com.solesonic.model.a2a.AgentAnswer.Outcome;
import org.a2aproject.sdk.client.TaskEvent;
import org.a2aproject.sdk.client.TaskUpdateEvent;
import org.a2aproject.sdk.spec.Artifact;
import org.a2aproject.sdk.spec.Task;
import org.a2aproject.sdk.spec.TaskArtifactUpdateEvent;
import org.a2aproject.sdk.spec.TaskState;
import org.a2aproject.sdk.spec.TaskStatus;
import org.a2aproject.sdk.spec.TextPart;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class A2AAgentQueryTest {

    private final List<String> received = new ArrayList<>();
    private final A2AAgentQuery query = new A2AAgentQuery(null, null, null,
            new A2AClientProperties(true, 60, new A2AClientProperties.Litellm("https://gateway.test", "key"), null), null, null);
    private final A2AAgentQuery.Collector collector = query.new Collector(UUID.randomUUID(), received::add);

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
}
