package com.solesonic.model.a2a;

import org.a2aproject.sdk.spec.Artifact;
import org.a2aproject.sdk.spec.DataPart;
import org.a2aproject.sdk.spec.TextPart;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class A2AHandoffExtensionTest {

    private static Artifact artifact(Object data) {
        return Artifact.builder().artifactId("h-1").name("handoff").parts(new DataPart(Map.of("handoff", data))).build();
    }

    @Test
    void aTransferNamesTheAgentAndTheMessage() {
        A2AHandoff handoff = A2AHandoffExtension.handoff(artifact(Map.of("action", "transfer", "agent", "jira",
                "carry", Map.of("message", "Make a story")))).orElseThrow();

        assertThat(handoff.isTransfer()).isTrue();
        assertThat(handoff.agent()).isEqualTo("jira");
        assertThat(handoff.message()).isEqualTo("Make a story");
    }

    @Test
    void aReleaseCarriesItsSummary() {
        A2AHandoff handoff = A2AHandoffExtension.handoff(artifact(Map.of("action", "release", "summary", "Done"))).orElseThrow();

        assertThat(handoff.isRelease()).isTrue();
        assertThat(handoff.summary()).isEqualTo("Done");
    }

    @Test
    void anythingElseIsNoHandoff() {
        assertThat(A2AHandoffExtension.handoff(artifact(Map.of("action", "transfer", "agent", "jira")))).isEmpty();
        assertThat(A2AHandoffExtension.handoff(artifact(Map.of("action", "steal")))).isEmpty();
        assertThat(A2AHandoffExtension.handoff(Artifact.builder().artifactId("a").name("answer")
                .parts(new TextPart("hello")).build())).isEmpty();
    }
}
