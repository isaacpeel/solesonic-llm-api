package com.solesonic.model.a2a;

import com.solesonic.model.model3d.Model3dKind;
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
    void aChangeToA3dModelNamesTheModelOrTheFile() {
        UUID source = UUID.randomUUID();
        List<Map<String, String>> change = List.of(Map.of("name", "Wrist rest", "prompt", "Remove the cord"));

        assertThat(order(Map.of("pieces", change, "sourceModelId", source.toString())))
                .contains(new A2AModel3dOrder(null, List.of(new A2AModel3dOrder.Piece("Wrist rest", "Remove the cord")), null, List.of(), source, null));
        assertThat(order(Map.of("pieces", change, "sourceAttachmentId", source.toString()))).get()
                .returns(source, A2AModel3dOrder::sourceAttachmentId).returns(true, A2AModel3dOrder::isEdit);
        assertThat(order(Map.of("pieces", change))).isEmpty();
        assertThat(order(Map.of("pieces", change, "sourceModelId", "the last one"))).isEmpty();
        assertThat(order(Map.of("pieces", change, "sourceModelId", source.toString(), "sourceAttachmentId", source.toString()))).isEmpty();
        assertThat(order(Map.of("pieces", List.of(change.getFirst(), change.getFirst()), "sourceModelId", source.toString()))).isEmpty();
    }

    @Test
    void anOrderCanHaveSeveralPicturesAndABadOneSpoilsIt() {
        UUID front = UUID.randomUUID();
        UUID back = UUID.randomUUID();
        List<Map<String, String>> dog = List.of(Map.of("name", "Dog", "prompt", "The dog"));

        assertThat(order(Map.of("kind", "sculpt", "pieces", dog, "attachmentIds", List.of(front.toString(), back.toString()))))
                .get().returns(List.of(front, back), A2AModel3dOrder::attachmentIds);
        assertThat(order(Map.of("kind", "sculpt", "pieces", dog, "attachmentIds", List.of("the first one")))).isEmpty();
    }

    private static Optional<A2AModel3dOrder> order(Map<String, Object> model3d) {
        return A2AHandoffExtension.handoff(artifact(Map.of("action", "generate_3d_model", "model3d", model3d))).map(A2AHandoff::model3dOrder);
    }

    @Test
    void a3dModelOrderCarriesWhatToMake() {
        UUID picture = UUID.randomUUID();

        assertThat(A2AHandoffExtension.handoff(artifact(Map.of("action", "generate_3d_model", "model3d",
                Map.of("kind", "sculpt", "pieces", List.of(Map.of("name", "Dog", "prompt", "The dog in the picture")), "sizeMm", 60.0, "attachmentId", picture.toString()))))
                .orElseThrow().model3dOrder())
                .isEqualTo(new A2AModel3dOrder(Model3dKind.SCULPT,
                        List.of(new A2AModel3dOrder.Piece("Dog", "The dog in the picture")), 60, List.of(picture)));
        assertThat(A2AHandoffExtension.handoff(artifact(Map.of("action", "generate_3d_model", "model3d",
                Map.of("kind", "part", "pieces", List.of(Map.of("name", "Box", "prompt", "A box"), Map.of("name", "Lid", "prompt", "A lid")))))).orElseThrow().model3dOrder())
                .isEqualTo(new A2AModel3dOrder(Model3dKind.PART,
                        List.of(new A2AModel3dOrder.Piece("Box", "A box"), new A2AModel3dOrder.Piece("Lid", "A lid")), null, List.of()));
        assertThat(A2AHandoffExtension.handoff(artifact(Map.of("action", "generate_3d_model", "model3d",
                Map.of("kind", "video", "pieces", List.of(Map.of("name", "Cube", "prompt", "A cube"))))))).isEmpty();
        assertThat(A2AHandoffExtension.handoff(artifact(Map.of("action", "generate_3d_model", "model3d",
                Map.of("kind", "part", "pieces", List.of(Map.of("name", "Box", "prompt", "A box"), Map.of("name", "Lid"))))))).isEmpty();
    }
}
