package com.solesonic.model.a2a;

import org.a2aproject.sdk.spec.Artifact;
import org.a2aproject.sdk.spec.DataPart;
import org.a2aproject.sdk.spec.TextPart;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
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
    void a3dModelOrderIsPassedOnAsTheExpertWroteItWithTheFilesItNames() {
        UUID front = UUID.randomUUID();
        UUID back = UUID.randomUUID();
        Map<String, Object> design = Map.of("kind", "part", "sizeMm", 60.0, "attachmentIds", List.of(front.toString(), back.toString()),
                "pieces", List.of(Map.of("name", "Box", "prompt", "A box", "at", List.of(0, 0, 0), "joined", List.of(1)), Map.of("name", "Lid", "prompt", "A lid")));

        assertThat(order(design)).contains(new A2AModel3dOrder(design, List.of(front, back), null));
    }

    @Test
    void aChangeToAnUploadedModelNamesItsFile() {
        UUID source = UUID.randomUUID();
        List<Map<String, String>> change = List.of(Map.of("name", "Wrist rest", "prompt", "Remove the cord"));

        assertThat(order(Map.of("pieces", change, "sourceAttachmentId", source.toString()))).get()
                .returns(source, A2AModel3dOrder::sourceAttachmentId).returns(List.of(), A2AModel3dOrder::attachmentIds);
    }

    @Test
    void anOrderWithoutPiecesOrWithABadFileIdIsNone() {
        List<Map<String, String>> dog = List.of(Map.of("name", "Dog", "prompt", "The dog"));

        assertThat(order(Map.of("kind", "part"))).isEmpty();
        assertThat(order(Map.of("kind", "part", "pieces", List.of()))).isEmpty();
        assertThat(order(Map.of("kind", "sculpt", "pieces", dog, "attachmentIds", List.of("the first one")))).isEmpty();
        assertThat(order(Map.of("pieces", dog, "sourceAttachmentId", "that file"))).isEmpty();
    }

    private static Optional<A2AModel3dOrder> order(Map<String, Object> model3d) {
        return A2AHandoffExtension.handoff(artifact(Map.of("action", "generate_3d_model", "model3d", model3d))).map(A2AHandoff::model3dOrder);
    }
}
