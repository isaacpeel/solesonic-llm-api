package com.solesonic.service.prompt;

import com.solesonic.config.a2a.A2AAgentRegistry;
import com.solesonic.model.model3d.Model3dKind;
import com.solesonic.service.chat.attachment.ChatAttachmentService;
import com.solesonic.service.decision.DecisionModel;
import com.solesonic.service.model3d.Generated3dModelService;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springaicommunity.typesafe.question.Noul;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Whether a plain chat message asks to make something with a 3D printer, or to change a 3D model of the chat. Such a message goes to the 3D printing expert,
 * which works out with the user what to make, a question at a time, and orders the model once they approve it
 * (A2AHandoffService). A request that is already complete goes there too, and gets the approval card at once: the decision
 * model can't tell the two apart.
 * <p>
 * On 55 labelled messages (2026-12-27) kev rated the 23 such requests 0.50 to 0.93 and 30 of the 32 others 0.46 or less;
 * the two above were how to export an STL from a CAD program, and a change to something made earlier.
 * <p>
 * Blocking; call it inside the turn's credential scope, which carries the user's key. No answer is no route, and
 * while the agent isn't registered the decision model isn't asked.
 */
@Service
public class Model3dRoute {

    static final Noul MODEL_3D_REQUEST = Noul.builder()
            .instructions("Is the user asking for help to make something with a 3D printer: a 3D model, an STL, or an object "
                    + "to print?")
            .whenTrue("a request to create, design, build or work out a 3D model, an STL or CAD file, or an object to 3D print, "
                    + "such as 'help me create a 3D model', 'I want to build an STL', 'can you design a bracket I can print' or "
                    + "'I need a replacement knob, can we print one'")
            .whenFalse("anything else, such as a question about 3D printers, filament, slicer settings or how to use a CAD "
                    + "program or fix its code, a request for a picture, a video, a chart or code, a data or machine learning "
                    + "model, or making something without a 3D printer")
            .build();

    /**
     * Asked instead once the chat holds a 3D model, which the message may be about. Not measured on labelled messages.
     */
    static final Noul MODEL_3D_REQUEST_OR_CHANGE = Noul.builder()
            .instructions("The conversation holds the 3D models listed. Is the user asking for a change to one of them, or for help to make "
                    + "something with a 3D printer?")
            .whenTrue("a request to change, fix, resize, cut, extend or remove something from one of the 3D models, such as 'make it 10 mm "
                    + "taller', 'remove the strap' or 'the hole is too small', or to create, design or build a 3D model, an STL or CAD file, or "
                    + "an object to 3D print")
            .whenFalse("anything else, such as thanks, a question about 3D printers, filament or slicer settings, a request for or a change to a "
                    + "picture, a video, a text or code, or another subject")
            .build();

    static final int MAX_DESCRIPTION_CHARACTERS = 300;

    private static final int MAX_MODELS = 10;

    private final DecisionModel decisionModel;
    private final A2AAgentRegistry agentRegistry;
    private final Generated3dModelService generated3dModelService;
    private final ChatAttachmentService chatAttachmentService;
    private final double threshold;
    private final String agentName;

    public Model3dRoute(DecisionModel decisionModel,
                        A2AAgentRegistry agentRegistry,
                        Generated3dModelService generated3dModelService,
                        ChatAttachmentService chatAttachmentService,
                        @Value("${solesonic.decision.model3d-route-threshold}") double threshold,
                        @Value("${solesonic.model3d-agent.name}") String agentName) {
        this.decisionModel = decisionModel;
        this.agentRegistry = agentRegistry;
        this.generated3dModelService = generated3dModelService;
        this.chatAttachmentService = chatAttachmentService;
        this.threshold = threshold;
        this.agentName = agentName;
    }

    /**
     * The registered name of the agent such a message goes to.
     */
    public String agentName() {
        return agentName;
    }

    /**
     * @param attachmentIds the message's own files: a 3D model among them always goes to the expert, whatever the message says
     */
    public boolean applies(UUID chatId, UUID userId, String message, Set<UUID> attachmentIds) {
        if (agentRegistry.agent(agentName).isEmpty()) {
            return false;
        }

        List<Model> models = models(chatId, userId);

        if (attachmentIds != null && models.stream().anyMatch(model -> model.uploaded() && attachmentIds.contains(model.id()))) {
            return true;
        }

        if (StringUtils.isBlank(message)) {
            return false;
        }

        if (models.isEmpty()) {
            return decisionModel.probability("3d model route", Map.of("message", message), MODEL_3D_REQUEST).orElse(0.0) >= threshold;
        }

        Map<String, ?> state = Map.of("message", message, "models", models.stream().map(Model::description).toList());

        return decisionModel.probability("3d model or change route", state, MODEL_3D_REQUEST_OR_CHANGE).orElse(0.0) >= threshold;
    }

    /**
     * A 3D model of the chat that can be changed.
     *
     * @param uploaded     whether it is a file the user attached, and {@code id} the attachment's
     * @param description  what was asked for, or the file's name
     * @param dimensionsMm width, depth and height; null for an uploaded file
     */
    public record Model(UUID id, boolean uploaded, String description, @Nullable Model3dKind kind, @Nullable List<Double> dimensionsMm) {
    }

    /**
     * The user's finished models of the chat, then the model files they uploaded to it, each newest first.
     */
    public List<Model> models(UUID chatId, UUID userId) {
        Stream<Model> made = generated3dModelService.completedForChat(chatId, userId).stream()
                .map(model -> new Model(model.getId(), false, shortened(model.getPrompt()), model.getKind(),
                        List.of(model.getWidthMm(), model.getDepthMm(), model.getHeightMm())));
        Stream<Model> uploaded = chatAttachmentService.forChat(chatId).reversed().stream()
                .filter(attachment -> ChatAttachmentService.isModel3d(attachment.contentType()))
                .map(attachment -> new Model(attachment.id(), true,
                        shortened(StringUtils.defaultIfBlank(attachment.fileName(), "3D model")), null, null));

        return Stream.concat(made.limit(MAX_MODELS), uploaded.limit(MAX_MODELS)).toList();
    }

    private static String shortened(String text) {
        return StringUtils.abbreviate(StringUtils.normalizeSpace(text), MAX_DESCRIPTION_CHARACTERS);
    }
}
