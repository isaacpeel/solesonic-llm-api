package com.solesonic.model.a2a;

import org.a2aproject.sdk.spec.Artifact;
import org.a2aproject.sdk.spec.DataPart;
import org.a2aproject.sdk.spec.Part;
import com.solesonic.model.model3d.Model3dKind;
import org.apache.commons.lang3.EnumUtils;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The A2A extension through which an agent moves the conversation: the experts orchestrator hands a chat to another
 * agent ({@code transfer}, to the jira agent), and that agent hands it back ({@code release}) when the conversation
 * leaves its domain. The 3D printing expert ends its conversation by ordering the pieces that the user approved
 * ({@code generate_3d_model}). It arrives as an artifact whose one data part is {@code {"handoff": {...}}}:
 * <pre>
 * {"handoff": {"action": "transfer", "agent": "jira", "reason": "intent", "carry": {"message": "..."}}}
 * {"handoff": {"action": "release", "summary": "..."}}
 * {"handoff": {"action": "generate_3d_model", "model3d": {"kind": "sculpt", "pieces": [{"name": "...", "prompt": "..."}],
 *                                                         "sizeMm": 80, "attachmentIds": ["..."]}}}
 * {"handoff": {"action": "generate_3d_model", "model3d": {"pieces": [{"name": "...", "prompt": "the change"}], "sourceModelId": "..."}}}
 * </pre>
 * The last one changes a model that exists; {@code sourceAttachmentId} in place of {@code sourceModelId} names a file the user uploaded.
 * What llm-api does with one is {@code A2AHandoffService}'s decision.
 */
public final class A2AHandoffExtension {

    public static final String URI = "urn:solesonic:a2a:extension:handoff:v1";
    static final String HANDOFF = "handoff";
    static final int MAX_CARRIED_CHARACTERS = 8000;

    private A2AHandoffExtension() {
    }

    public static Optional<A2AHandoff> handoff(Artifact artifact) {
        if (artifact == null || artifact.parts() == null) {
            return Optional.empty();
        }

        for (Part<?> part : artifact.parts()) {
            if (part instanceof DataPart dataPart
                    && dataPart.data() instanceof Map<?, ?> data
                    && data.get(HANDOFF) instanceof Map<?, ?> handoff) {
                return read(handoff);
            }
        }

        return Optional.empty();
    }

    private static Optional<A2AHandoff> read(Map<?, ?> handoff) {
        String action = handoff.get("action") instanceof String value ? value : null;

        if (A2AHandoff.TRANSFER.equals(action)) {
            String agent = handoff.get("agent") instanceof String value ? StringUtils.strip(value) : null;
            String message = handoff.get("carry") instanceof Map<?, ?> carry && carry.get("message") instanceof String value
                    ? StringUtils.abbreviate(value, MAX_CARRIED_CHARACTERS) : null;

            if (StringUtils.isAnyBlank(agent, message)) {
                return Optional.empty();
            }

            return Optional.of(new A2AHandoff(A2AHandoff.TRANSFER, agent, message, null));
        }

        if (A2AHandoff.RELEASE.equals(action)) {
            String summary = handoff.get("summary") instanceof String value ? StringUtils.abbreviate(value, 500) : null;
            return Optional.of(new A2AHandoff(A2AHandoff.RELEASE, null, null, summary));
        }

        if (A2AHandoff.GENERATE_3D_MODEL.equals(action) && handoff.get("model3d") instanceof Map<?, ?> model3d) {
            return model3dOrder(model3d)
                    .map(order -> new A2AHandoff(A2AHandoff.GENERATE_3D_MODEL, null, null, null, order));
        }

        return Optional.empty();
    }

    private static Optional<A2AModel3dOrder> model3dOrder(Map<?, ?> model3d) {
        Model3dKind kind = model3d.get("kind") instanceof String value ? EnumUtils.getEnumIgnoreCase(Model3dKind.class, value) : null;
        List<A2AModel3dOrder.Piece> pieces = pieces(model3d.get("pieces"));

        Integer sizeMm = model3d.get("sizeMm") instanceof Number value ? value.intValue() : null;
        A2AModel3dOrder order;

        try {
            order = new A2AModel3dOrder(kind, pieces, sizeMm, attachmentIds(model3d),
                    id(model3d.get("sourceModelId")), id(model3d.get("sourceAttachmentId")));
        } catch (IllegalArgumentException _) {
            return Optional.empty();
        }

        boolean usable = order.isEdit()
                ? pieces.size() == 1 && (order.sourceModelId() == null || order.sourceAttachmentId() == null)
                : kind != null && !pieces.isEmpty();

        return usable ? Optional.of(order) : Optional.empty();
    }

    /**
     * An expert from before a model could have several pictures sends {@code attachmentId}.
     */
    private static List<UUID> attachmentIds(Map<?, ?> model3d) {
        if (model3d.get("attachmentIds") instanceof List<?> values) {
            return values.stream().map(value -> UUID.fromString(String.valueOf(value))).toList();
        }

        UUID attachmentId = id(model3d.get("attachmentId"));

        return attachmentId == null ? List.of() : List.of(attachmentId);
    }

    private static UUID id(Object value) {
        return value instanceof String id ? UUID.fromString(id) : null;
    }

    /**
     * Empty when any piece is unusable: part of a design is no use to the user.
     */
    private static List<A2AModel3dOrder.Piece> pieces(Object value) {
        if (!(value instanceof List<?> entries)) {
            return List.of();
        }

        List<A2AModel3dOrder.Piece> pieces = new ArrayList<>();

        for (Object entry : entries) {
            if (!(entry instanceof Map<?, ?> piece)
                    || !(piece.get("name") instanceof String name) || StringUtils.isBlank(name)
                    || !(piece.get("prompt") instanceof String prompt) || StringUtils.isBlank(prompt)) {
                return List.of();
            }

            pieces.add(new A2AModel3dOrder.Piece(name, prompt));
        }

        return List.copyOf(pieces);
    }
}
