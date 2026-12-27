package com.solesonic.model.a2a;

import com.solesonic.model.model3d.Model3dKind;
import org.a2aproject.sdk.spec.Artifact;
import org.a2aproject.sdk.spec.DataPart;
import org.a2aproject.sdk.spec.TextPart;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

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

    @Test
    void a3dModelOrderCarriesWhatToMake() {
        UUID picture = UUID.randomUUID();

        assertThat(A2AHandoffExtension.handoff(artifact(Map.of("action", "generate_3d_model", "model3d",
                Map.of("kind", "sculpt", "prompt", "The dog in the picture", "sizeMm", 60.0, "attachmentId", picture.toString()))))
                .orElseThrow().model3dOrder())
                .isEqualTo(new A2AModel3dOrder(Model3dKind.SCULPT, "The dog in the picture", 60, picture));
        assertThat(A2AHandoffExtension.handoff(artifact(Map.of("action", "generate_3d_model", "model3d",
                Map.of("kind", "part", "prompt", "A 20 mm cube")))).orElseThrow().model3dOrder())
                .isEqualTo(new A2AModel3dOrder(Model3dKind.PART, "A 20 mm cube", null, null));
        assertThat(A2AHandoffExtension.handoff(artifact(Map.of("action", "generate_3d_model", "model3d",
                Map.of("kind", "video", "prompt", "A cube"))))).isEmpty();
    }
}
