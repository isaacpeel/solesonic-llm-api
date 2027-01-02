package com.solesonic.service.routing;

import com.solesonic.exception.model3d.Model3dServiceException;
import com.solesonic.model.chat.attachment.ChatAttachment;
import com.solesonic.model.chat.attachment.ChatAttachmentSummary;
import com.solesonic.service.chat.attachment.ChatAttachmentService;
import com.solesonic.service.image.ReferenceImageResolver;
import com.solesonic.service.model3d.Generated3dModelService;
import com.solesonic.service.model3d.Model3dServiceClient;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springaicommunity.typesafe.question.Noul;
import org.springframework.stereotype.Component;

/**
 * The 3D printing expert works out with the user what to make, a question at a time, and orders the model once they approve it
 * ({@link ExpertDelegation}). It also changes a 3D model of the chat. A request that is already complete goes there too, and gets the
 * approval card at once: the decision model can't tell the two apart.
 * <p>
 * On 55 labelled messages (2026-12-27) kev rated the 23 such requests 0.50 to 0.93 and 30 of the 32 others 0.46 or less;
 * the two above were how to export an STL from a CAD program, and a change to something made earlier.
 */
@Component
public class Model3dExpert implements ExpertRoute {
    private static final Logger log = LoggerFactory.getLogger(Model3dExpert.class);

    static final String AGENT_NAME = "model3d";

    /** Message metadata: the chat's 3D models that the expert can have changed. */
    static final String MODELS_KEY = "solesonic/models";

    /** Message metadata: under which id the 3D service keeps the chat's latest pictures, so the expert can look at them. */
    static final String PICTURES_KEY = "solesonic/pictures";

    static final double THRESHOLD = 0.5;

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

    private final Generated3dModelService generated3dModelService;
    private final ChatAttachmentService chatAttachmentService;
    private final ChatContext chatContext;
    private final ReferenceImageResolver referenceImageResolver;
    private final Model3dServiceClient model3dServiceClient;

    public Model3dExpert(Generated3dModelService generated3dModelService,
                         ChatAttachmentService chatAttachmentService,
                         ChatContext chatContext,
                         ReferenceImageResolver referenceImageResolver,
                         Model3dServiceClient model3dServiceClient) {
        this.generated3dModelService = generated3dModelService;
        this.chatAttachmentService = chatAttachmentService;
        this.chatContext = chatContext;
        this.referenceImageResolver = referenceImageResolver;
        this.model3dServiceClient = model3dServiceClient;
    }

    @Override
    public String agentName() {
        return AGENT_NAME;
    }

    @Override
    public List<Intent> intents(RoutingTurn turn) {
        List<String> models = models(turn).stream().map(Model::description).toList();

        return List.of(models.isEmpty()
                ? Intent.match("3d model", MODEL_3D_REQUEST, THRESHOLD)
                : Intent.match("3d model or change", MODEL_3D_REQUEST_OR_CHANGE, THRESHOLD, Map.of("models", models)));
    }

    /**
     * A 3D model among the message's own files is the expert's, whatever the message says.
     */
    @Override
    public boolean claims(RoutingTurn turn) {
        return !turn.attachmentIds().isEmpty()
                && models(turn).stream().anyMatch(model -> model.uploaded() && turn.attachmentIds().contains(model.id()));
    }

    @Override
    public Map<String, Object> context(RoutingTurn turn) {
        Map<String, Object> context = new LinkedHashMap<>(chatContext.of(turn));
        List<Map<String, Object>> models = models(turn).stream().map(Model3dExpert::metadata).toList();

        if (!models.isEmpty()) {
            context.put(MODELS_KEY, models);
        }

        picturesId(turn).ifPresent(picturesId -> context.put(PICTURES_KEY, picturesId.toString()));

        return context;
    }

    /**
     * Without the pictures the expert still has their descriptions, so failing to hand them over doesn't stop the message.
     */
    private Optional<UUID> picturesId(RoutingTurn turn) {
        List<UUID> attachmentIds = chatAttachmentService.latestForChat(turn.chatId(), turn.userId()).stream()
                .map(ChatAttachmentSummary::id)
                .toList();
        List<byte[]> images = referenceImageResolver.usableAttachments(turn.userId(), attachmentIds).stream()
                .limit(Model3dServiceClient.MAX_PICTURES)
                .map(ChatAttachment::getFileData)
                .toList();

        if (images.isEmpty()) {
            return Optional.empty();
        }

        try {
            return Optional.of(model3dServiceClient.keepPictures(images));
        } catch (Model3dServiceException model3dServiceException) {
            log.warn("The 3D expert won't see the pictures of chat {}: {}", turn.chatId(), model3dServiceException.getMessage());
            return Optional.empty();
        }
    }

    private static Map<String, Object> metadata(Model model) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("id", model.id().toString());
        metadata.put("uploaded", model.uploaded());
        metadata.put("description", model.description());

        if (model.kind() != null) {
            metadata.put("kind", model.kind());
        }

        if (model.dimensionsMm() != null) {
            metadata.put("dimensionsMm", model.dimensionsMm());
        }

        return metadata;
    }

    /**
     * A 3D model of the chat that can be changed.
     *
     * @param uploaded     whether it is a file the user attached, and {@code id} the attachment's
     * @param kind         sculpt or part; null for an uploaded file
     * @param description  what was asked for, or the file's name
     * @param dimensionsMm width, depth and height; null for an uploaded file
     */
    record Model(UUID id, boolean uploaded, String description, @Nullable String kind, @Nullable List<Double> dimensionsMm) {
    }

    /**
     * The user's finished models of the chat, then the model files they uploaded to it, each newest first.
     */
    private List<Model> models(RoutingTurn turn) {
        Stream<Model> made = generated3dModelService.completedForChat(turn.chatId(), turn.userId()).stream()
                .map(model -> new Model(model.modelId(), false, shortened(model.prompt()), model.kind(), model.dimensionsMm()));
        Stream<Model> uploaded = chatAttachmentService.forChat(turn.chatId()).reversed().stream()
                .filter(attachment -> ChatAttachmentService.isModel3d(attachment.contentType()))
                .map(attachment -> new Model(attachment.id(), true,
                        shortened(StringUtils.defaultIfBlank(attachment.fileName(), "3D model")), null, null));

        return Stream.concat(made.limit(MAX_MODELS), uploaded.limit(MAX_MODELS)).toList();
    }

    private static String shortened(String text) {
        return StringUtils.abbreviate(StringUtils.normalizeSpace(text), MAX_DESCRIPTION_CHARACTERS);
    }
}
