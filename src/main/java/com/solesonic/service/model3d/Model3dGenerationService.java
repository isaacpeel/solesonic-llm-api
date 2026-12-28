package com.solesonic.service.model3d;

import com.solesonic.exception.model3d.Model3dGenerationException;
import com.solesonic.model.chat.attachment.ChatAttachment;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.model3d.Generated3dModel;
import com.solesonic.model.model3d.Generated3dModelSummary;
import com.solesonic.model.model3d.Model3dFormat;
import com.solesonic.model.model3d.Model3dKind;
import com.solesonic.service.chat.attachment.ChatAttachmentService;
import com.solesonic.service.image.ReferenceImageResolver;
import com.solesonic.service.llm.UserLlmKeyService;
import com.solesonic.service.user.UserProfileService;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.solesonic.model.model3d.Model3dErrorCode.INVALID_PROMPT;
import static com.solesonic.model.model3d.Model3dErrorCode.INVALID_SIZE;
import static com.solesonic.model.model3d.Model3dErrorCode.INVALID_SOURCE_MODEL;
import static com.solesonic.model.model3d.Model3dErrorCode.RATE_LIMITED;

/**
 * Starts 3D models. Making one takes minutes, so this only queues the job with the 3D service and records it;
 * {@link Model3dJobPoller} follows it to the end. A user has one design at a time,
 * because they share one GPU and one design model; the pieces of a design are queued together.
 */
@Service
public class Model3dGenerationService {
    private static final Logger log = LoggerFactory.getLogger(Model3dGenerationService.class);

    static final int MIN_SIZE_MM = 10;
    static final int MAX_SIZE_MM = 1000;

    private final Model3dServiceClient model3dServiceClient;
    private final Generated3dModelService generated3dModelService;
    private final ReferenceImageResolver referenceImageResolver;
    private final UserProfileService userProfileService;
    private final UserLlmKeyService userLlmKeyService;
    private final ChatAttachmentService chatAttachmentService;
    private final int maxPendingPerUser;

    public Model3dGenerationService(Model3dServiceClient model3dServiceClient,
                                    Generated3dModelService generated3dModelService,
                                    ReferenceImageResolver referenceImageResolver,
                                    UserProfileService userProfileService,
                                    UserLlmKeyService userLlmKeyService,
                                    ChatAttachmentService chatAttachmentService,
                                    @Value("${solesonic.llm.model3d.max-pending-per-user}") int maxPendingPerUser) {
        this.model3dServiceClient = model3dServiceClient;
        this.generated3dModelService = generated3dModelService;
        this.referenceImageResolver = referenceImageResolver;
        this.userProfileService = userProfileService;
        this.userLlmKeyService = userLlmKeyService;
        this.chatAttachmentService = chatAttachmentService;
        this.maxPendingPerUser = maxPendingPerUser;
    }

    /**
     * The first usable image attached to the message is what a sculpt is made from, or a part's reference picture.
     *
     * @param sizeMm the longest side of a sculpt, or null for the default; ignored for a part, whose prompt holds its dimensions
     */
    public Generated3dModelSummary start(Model3dKind kind, String prompt, Integer sizeMm, List<UUID> referenceAttachmentIds,
                                         UUID userId, UUID chatId) {
        return startPiece(kind, prompt, sizeMm, referenceAttachmentIds, userId, chatId, 0);
    }

    /**
     * As {@link #start}, for one piece of a design: the {@code startedPieces} before it don't count against the user's limit.
     */
    public Generated3dModelSummary startPiece(Model3dKind kind, String prompt, Integer sizeMm, List<UUID> referenceAttachmentIds,
                                              UUID userId, UUID chatId, int startedPieces) {
        String trimmedPrompt = requirePrompt(prompt);
        Integer sculptSizeMm = kind == Model3dKind.SCULPT ? sizeMm : null;

        if (sculptSizeMm != null && (sculptSizeMm < MIN_SIZE_MM || sculptSizeMm > MAX_SIZE_MM)) {
            throw new Model3dGenerationException(INVALID_SIZE);
        }

        requireRoom(userId, startedPieces);

        Optional<ChatAttachment> attachment = picture(userId, referenceAttachmentIds);

        Model3dServiceClient.ProviderModel providerModel = model3dServiceClient.create(kind, trimmedPrompt, sculptSizeMm,
                attachment.map(ChatAttachment::getFileData).orElse(null), username(userId), userLlmKeyService.requireKey(userId));

        Generated3dModel generated3dModel = generated3dModelService.create(userId, chatId, kind, trimmedPrompt, providerModel,
                attachment.map(ChatAttachment::getId).orElse(null));

        return generated3dModelService.summary(generated3dModel);
    }

    /**
     * Starts a change to a model that exists, which gives a new one: the user's own finished {@code previousModelId}, or the model file
     * {@code sourceAttachmentId} they uploaded, whichever is given. CAD stays CAD, so it is recorded as a part; triangles, which come
     * without a STEP file, as a sculpt.
     */
    public Generated3dModelSummary startEdit(String prompt, UUID previousModelId, UUID sourceAttachmentId,
                                             List<UUID> referenceAttachmentIds, UUID userId, UUID chatId) {
        String trimmedPrompt = requirePrompt(prompt);

        requireRoom(userId, 0);

        Source source = previousModelId == null ? uploaded(sourceAttachmentId, userId) : earlier(previousModelId, userId);
        Optional<ChatAttachment> attachment = picture(userId, referenceAttachmentIds);
        LlmApiKey llmApiKey = userLlmKeyService.requireKey(userId);
        UUID sourceId = model3dServiceClient.upload(source.data(), source.format());

        Model3dServiceClient.ProviderModel providerModel = model3dServiceClient.createEdit(trimmedPrompt, sourceId,
                attachment.map(ChatAttachment::getFileData).orElse(null), username(userId), llmApiKey);

        Generated3dModel generated3dModel = generated3dModelService.createEdit(userId, chatId,
                source.format() == Model3dFormat.STEP ? Model3dKind.PART : Model3dKind.SCULPT, trimmedPrompt, providerModel,
                attachment.map(ChatAttachment::getId).orElse(null), previousModelId, sourceAttachmentId);

        return generated3dModelService.summary(generated3dModel);
    }

    private record Source(byte[] data, Model3dFormat format) {
    }

    private Source earlier(UUID modelId, UUID userId) {
        Generated3dModel generated3dModel = generated3dModelService.completed(modelId, userId)
                .orElseThrow(() -> new Model3dGenerationException(INVALID_SOURCE_MODEL));
        Model3dFormat format = generated3dModel.getKind() == Model3dKind.PART ? Model3dFormat.STEP : Model3dFormat.THREE_MF;

        try {
            return new Source(Files.readAllBytes(generated3dModelService.filePath(modelId, format)), format);
        } catch (IOException ioException) {
            log.error("Could not read the {} file of 3D model {}: {}", format.value(), modelId, ioException.getMessage());
            throw new Model3dGenerationException(INVALID_SOURCE_MODEL, ioException);
        }
    }

    private Source uploaded(UUID attachmentId, UUID userId) {
        return chatAttachmentService.attachments(userId, Set.of(attachmentId)).stream()
                .flatMap(attachment -> Model3dFormat.ofContentType(attachment.getContentType())
                        .map(format -> new Source(attachment.getFileData(), format))
                        .stream())
                .findFirst()
                .orElseThrow(() -> new Model3dGenerationException(INVALID_SOURCE_MODEL));
    }

    private static String requirePrompt(String prompt) {
        String trimmedPrompt = StringUtils.trimToNull(prompt);

        if (trimmedPrompt == null) {
            throw new Model3dGenerationException(INVALID_PROMPT);
        }

        return trimmedPrompt;
    }

    private void requireRoom(UUID userId, int startedPieces) {
        if (generated3dModelService.countPendingForUser(userId) >= maxPendingPerUser + startedPieces) {
            log.info("Refusing a 3D model for user {}: {} already being made", userId, maxPendingPerUser);
            throw new Model3dGenerationException(RATE_LIMITED);
        }
    }

    private Optional<ChatAttachment> picture(UUID userId, List<UUID> referenceAttachmentIds) {
        return referenceImageResolver.usableAttachments(userId, referenceAttachmentIds).stream().findFirst();
    }

    private String username(UUID userId) {
        return userProfileService.username(userId)
                .filter(StringUtils::isNotBlank)
                .orElse(userId.toString());
    }
}
