package com.solesonic.service.model3d;

import com.solesonic.exception.model3d.Model3dGenerationException;
import com.solesonic.model.model3d.Generated3dModel;
import com.solesonic.model.model3d.Generated3dModelSummary;
import com.solesonic.model.model3d.Model3dErrorCode;
import com.solesonic.model.model3d.Model3dFormat;
import com.solesonic.model.model3d.Model3dKind;
import com.solesonic.model.model3d.Model3dStatus;
import com.solesonic.model.user.UserFilter;
import com.solesonic.repository.model3d.Generated3dModelRepository;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.user.UserProfileService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Stores 3D model jobs and their files, and reads them back.
 * <p>
 * A row is written when the 3D service accepts a job and updated by {@link Model3dJobPoller} until the job ends. The finished
 * files are downloaded once into {@code solesonic.llm.model3d.storage-directory} as {@code <id>.<format>}.
 */
@Service
public class Generated3dModelService {
    private static final Logger log = LoggerFactory.getLogger(Generated3dModelService.class);

    private static final String MODELS_PATH = "/3d-models/";
    private static final String CONTENT_SUFFIX = "/content";
    private static final String THUMBNAIL_EXTENSION = ".png";

    private final Generated3dModelRepository generated3dModelRepository;
    private final UserRequestContext userRequestContext;
    private final UserProfileService userProfileService;
    private final Model3dServiceClient model3dServiceClient;
    private final Path storageDirectory;
    private final String contextPath;

    public Generated3dModelService(Generated3dModelRepository generated3dModelRepository,
                                   UserRequestContext userRequestContext,
                                   UserProfileService userProfileService,
                                   Model3dServiceClient model3dServiceClient,
                                   @Value("${solesonic.llm.model3d.storage-directory}") Path storageDirectory,
                                   @Value("${server.servlet.context-path}") String contextPath) {
        this.generated3dModelRepository = generated3dModelRepository;
        this.userRequestContext = userRequestContext;
        this.userProfileService = userProfileService;
        this.model3dServiceClient = model3dServiceClient;
        this.storageDirectory = storageDirectory.toAbsolutePath().normalize();
        this.contextPath = contextPath;
    }

    /**
     * Records a job the 3D service has accepted. Its message is unknown mid-turn; {@link #bind} claims it later.
     */
    @Transactional
    public Generated3dModel create(UUID userId, UUID chatId, Model3dKind kind, String prompt,
                                   Model3dServiceClient.ProviderModel providerModel, List<UUID> referenceAttachmentIds) {
        return createEdit(userId, chatId, kind, prompt, providerModel, referenceAttachmentIds, null, null);
    }

    /**
     * As {@link #create}, for a change of an earlier model or of an uploaded one: one of the last two is set.
     */
    @Transactional
    public Generated3dModel createEdit(UUID userId, UUID chatId, Model3dKind kind, String prompt,
                                       Model3dServiceClient.ProviderModel providerModel, List<UUID> referenceAttachmentIds,
                                       UUID previousModelId, UUID sourceAttachmentId) {
        Generated3dModel generated3dModel = new Generated3dModel();
        generated3dModel.setUserId(userId);
        generated3dModel.setChatId(chatId);
        generated3dModel.setKind(kind);
        generated3dModel.setPrompt(prompt);
        generated3dModel.setProviderModelId(providerModel.id());
        generated3dModel.setStatus(providerModel.modelStatus());
        generated3dModel.setProgress(providerModel.progress());
        generated3dModel.setReferenceAttachmentIds(referenceAttachmentIds.isEmpty() ? null : referenceAttachmentIds);
        generated3dModel.setPreviousModelId(previousModelId);
        generated3dModel.setSourceAttachmentId(sourceAttachmentId);
        generated3dModel.setCreated(ZonedDateTime.now());

        Generated3dModel stored = generated3dModelRepository.save(generated3dModel);

        log.info("Recorded 3D model {} ({}) for user {} on chat {}", stored.getId(), kind.value(), userId, chatId);

        return stored;
    }

    @Transactional
    public void recordProgress(UUID modelId, Model3dStatus status, int progress) {
        Generated3dModel generated3dModel = require(modelId);
        generated3dModel.setStatus(status);
        generated3dModel.setProgress(progress);

        generated3dModelRepository.save(generated3dModel);
    }

    /**
     * @param dimensionsMm the measured width, depth and height
     */
    @Transactional
    public Generated3dModel complete(UUID modelId, List<Double> dimensionsMm) {
        Generated3dModel generated3dModel = require(modelId);
        generated3dModel.setStatus(Model3dStatus.COMPLETED);
        generated3dModel.setProgress(100);
        generated3dModel.setWidthMm(dimensionsMm.get(0));
        generated3dModel.setDepthMm(dimensionsMm.get(1));
        generated3dModel.setHeightMm(dimensionsMm.get(2));
        generated3dModel.setCompleted(ZonedDateTime.now());

        return generated3dModelRepository.save(generated3dModel);
    }

    @Transactional
    public Generated3dModel fail(UUID modelId, Model3dErrorCode errorCode) {
        return fail(modelId, errorCode, null);
    }

    /**
     * @param errorDetail user-safe text to show in place of the error code's own, or null
     */
    @Transactional
    public Generated3dModel fail(UUID modelId, Model3dErrorCode errorCode, String errorDetail) {
        Generated3dModel generated3dModel = require(modelId);
        generated3dModel.setStatus(Model3dStatus.FAILED);
        generated3dModel.setErrorCode(errorCode);
        generated3dModel.setErrorDetail(errorDetail);
        generated3dModel.setCompleted(ZonedDateTime.now());

        return generated3dModelRepository.save(generated3dModel);
    }

    @Transactional(readOnly = true)
    public List<Generated3dModel> pending() {
        return generated3dModelRepository.findPending();
    }

    @Transactional(readOnly = true)
    public long countPendingForUser(UUID userId) {
        return generated3dModelRepository.countPendingByUserId(userId);
    }

    /**
     * The status the client polls, for the caller's own model. A pending one carries the 3D service's live reading and message.
     * Deliberately not transactional: no pooled connection is held while the service answers.
     */
    public Generated3dModelSummary metadata(UUID modelId) {
        Generated3dModel generated3dModel = get(modelId);
        Generated3dModelSummary generated3dModelSummary = summary(generated3dModel);

        if (!generated3dModel.getStatus().isPending()) {
            return generated3dModelSummary;
        }

        try {
            Model3dServiceClient.ProviderModel providerModel = model3dServiceClient.retrieve(generated3dModel.getProviderModelId());

            return generated3dModelSummary.withLiveProgress(Math.min(99, providerModel.progress()), providerModel.progressMessage());
        } catch (Model3dGenerationException _) {
            return generated3dModelSummary;
        }
    }

    /**
     * One of the files of the caller's own finished model, on disk.
     */
    @Transactional(readOnly = true)
    public Path content(UUID modelId, Model3dFormat format) {
        return readyFile(get(modelId), format);
    }

    /**
     * One of the files of any user's finished model, for the {@code image-admin} role.
     */
    @Transactional(readOnly = true)
    public Path contentAny(UUID modelId, Model3dFormat format) {
        return readyFile(require(modelId), format);
    }

    private Path readyFile(Generated3dModel generated3dModel, Model3dFormat format) {
        UUID modelId = generated3dModel.getId();

        if (!generated3dModel.getKind().formats().contains(format)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "3D model " + modelId + " has no " + format.value() + " file");
        }

        Path file = filePath(modelId, format);

        if (generated3dModel.getStatus() != Model3dStatus.COMPLETED || !Files.isRegularFile(file)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "3D model " + modelId + " is not ready");
        }

        return file;
    }

    /**
     * A still of the caller's own finished model, drawn from its STL on first request and kept after that.
     * Deliberately not transactional, like {@link #thumbnailAny}: no pooled connection is held while it is drawn.
     */
    public Path thumbnail(UUID modelId) {
        return thumbnail(get(modelId));
    }

    /**
     * A still of any user's finished model, for the {@code image-admin} role.
     */
    public Path thumbnailAny(UUID modelId) {
        return thumbnail(require(modelId));
    }

    private Path thumbnail(Generated3dModel generated3dModel) {
        UUID modelId = generated3dModel.getId();
        Path stl = readyFile(generated3dModel, Model3dFormat.STL);
        Path thumbnail = thumbnailPath(modelId);

        if (Files.isRegularFile(thumbnail)) {
            return thumbnail;
        }

        try {
            StlThumbnailRenderer.render(stl, thumbnail);
        } catch (IOException ioException) {
            log.warn("Could not draw a thumbnail of 3D model {}: {}", modelId, ioException.getMessage());
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No thumbnail for 3D model " + modelId, ioException);
        }

        return thumbnail;
    }

    private Path thumbnailPath(UUID modelId) {
        return storageDirectory.resolve(modelId + THUMBNAIL_EXTENSION);
    }

    /**
     * Where one of a model's files is, or is downloaded to.
     */
    public Path filePath(UUID modelId, Model3dFormat format) {
        return storageDirectory.resolve(modelId + "." + format.value());
    }

    /**
     * Models bound to the turns of this conversation, for hydrating history.
     */
    @Transactional(readOnly = true)
    public List<Generated3dModelSummary> forChat(UUID chatId) {
        return generated3dModelRepository.findBoundByChatId(chatId).stream().map(this::summary).toList();
    }

    /**
     * The user's finished models of this conversation, newest first.
     */
    @Transactional(readOnly = true)
    public List<Generated3dModel> completedForChat(UUID chatId, UUID userId) {
        return generated3dModelRepository.findByChatIdAndUserIdAndStatusOrderByCreatedDesc(chatId, userId, Model3dStatus.COMPLETED);
    }

    /**
     * The user's own finished model, to be changed. Not request-scoped.
     */
    @Transactional(readOnly = true)
    public Optional<Generated3dModel> completed(UUID modelId, UUID userId) {
        return generated3dModelRepository.findByIdAndUserId(modelId, userId)
                .filter(generated3dModel -> generated3dModel.getStatus() == Model3dStatus.COMPLETED);
    }

    /**
     * Models requested since a turn began: what that turn's {@code RUN_FINISHED} payload carries.
     */
    @Transactional(readOnly = true)
    public List<Generated3dModelSummary> forChatSince(UUID chatId, ZonedDateTime since) {
        return generated3dModelRepository.findByChatIdSince(chatId, since).stream().map(this::summary).toList();
    }

    /**
     * Attaches every unbound model of this chat to the assistant turn that has just been written.
     */
    @Transactional
    public void bind(UUID chatId, UUID chatMessageId) {
        int bound = generated3dModelRepository.bind(chatId, chatMessageId);

        if (bound > 0) {
            log.info("Bound {} generated 3D model(s) to chat message {}", bound, chatMessageId);
        }
    }

    /**
     * Discards every model of a conversation that is being deleted, with its files. Not user-scoped: the caller has
     * established that the conversation may be deleted.
     */
    @Transactional
    public void deleteForChat(UUID chatId) {
        deleteAll(generated3dModelRepository.findByChatId(chatId), "chat " + chatId);
    }

    /**
     * Discards every model of a message that is being deleted, with its files.
     */
    @Transactional
    public void deleteForChatMessage(UUID chatMessageId) {
        deleteAll(generated3dModelRepository.findByChatMessageId(chatMessageId), "chat message " + chatMessageId);
    }

    /**
     * The caller's own models, newest first.
     */
    @Transactional(readOnly = true)
    public Page<Generated3dModelSummary> list(Pageable pageable) {
        return generated3dModelRepository.findByUserIdOrderByCreatedDesc(userRequestContext.getUserId(), pageable).map(this::summary);
    }

    /**
     * Every user's models with their owners' names, newest first, for the {@code image-admin} role. {@code userIdFilter}
     * or {@code username} narrows the listing to one user.
     */
    @Transactional(readOnly = true)
    public Page<Generated3dModelSummary> listAll(UUID userIdFilter, String username, Pageable pageable) {
        UserFilter userFilter = userProfileService.filter(userIdFilter, username);

        if (userFilter.matchesNobody()) {
            return Page.empty(pageable);
        }

        Page<Generated3dModel> generated3dModels = userFilter.userId() == null
                ? generated3dModelRepository.findAllByOrderByCreatedDesc(pageable)
                : generated3dModelRepository.findByUserIdOrderByCreatedDesc(userFilter.userId(), pageable);

        Map<UUID, String> usernames = userProfileService.usernames(generated3dModels.map(Generated3dModel::getUserId).getContent());

        return generated3dModels.map(generated3dModel -> summary(generated3dModel).withUsername(usernames.get(generated3dModel.getUserId())));
    }

    /**
     * Renames the caller's own model.
     */
    @Transactional
    public Generated3dModelSummary rename(UUID modelId, String name) {
        return rename(get(modelId), name);
    }

    /**
     * Renames any user's model, for the {@code image-admin} role. Names the owner, like the admin listing.
     */
    @Transactional
    public Generated3dModelSummary renameAny(UUID modelId, String name) {
        Generated3dModel generated3dModel = require(modelId);
        UUID ownerId = generated3dModel.getUserId();

        return rename(generated3dModel, name).withUsername(userProfileService.usernames(List.of(ownerId)).get(ownerId));
    }

    /**
     * Deletes the caller's own model and its files.
     */
    @Transactional
    public void delete(UUID modelId) {
        deleteAll(List.of(get(modelId)), "its owner");
    }

    /**
     * Deletes any user's model and its files, for the {@code image-admin} role.
     */
    @Transactional
    public void deleteAny(UUID modelId) {
        deleteAll(List.of(require(modelId)), "admin request");
    }

    private Generated3dModelSummary rename(Generated3dModel generated3dModel, String name) {
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A name is required");
        }

        generated3dModel.setName(name.strip());

        return summary(generated3dModelRepository.save(generated3dModel));
    }

    public Generated3dModelSummary summary(Generated3dModel generated3dModel) {
        return new Generated3dModelSummary(
                generated3dModel.getId(),
                generated3dModel.getChatId(),
                generated3dModel.getChatMessageId(),
                generated3dModel.getKind(),
                generated3dModel.getPrompt(),
                contextPath + MODELS_PATH + generated3dModel.getId() + CONTENT_SUFFIX,
                generated3dModel.getKind().formats(),
                generated3dModel.getStatus(),
                generated3dModel.getProgress(),
                null,
                generated3dModel.getErrorCode(),
                errorMessage(generated3dModel),
                generated3dModel.getWidthMm() == null
                        ? null
                        : List.of(generated3dModel.getWidthMm(), generated3dModel.getDepthMm(), generated3dModel.getHeightMm()),
                generated3dModel.getCreated(),
                generated3dModel.getCompleted(),
                generated3dModel.getUserId(),
                generated3dModel.getName(),
                generated3dModel.getPreviousModelId() != null || generated3dModel.getSourceAttachmentId() != null,
                null);
    }

    private static String errorMessage(Generated3dModel generated3dModel) {
        if (generated3dModel.getErrorDetail() != null) {
            return generated3dModel.getErrorDetail();
        }

        return generated3dModel.getErrorCode() == null ? null : generated3dModel.getErrorCode().userMessage();
    }

    private void deleteAll(List<Generated3dModel> generated3dModels, String owner) {
        if (generated3dModels.isEmpty()) {
            return;
        }

        generated3dModelRepository.deleteAll(generated3dModels);
        generated3dModels.forEach(this::deleteFiles);

        log.info("Deleted {} generated 3D model(s) of {}", generated3dModels.size(), owner);
    }

    private void deleteFiles(Generated3dModel generated3dModel) {
        for (Model3dFormat format : generated3dModel.getKind().formats()) {
            try {
                Files.deleteIfExists(filePath(generated3dModel.getId(), format));
            } catch (IOException ioException) {
                log.warn("Could not delete the {} file of 3D model {}: {}", format.value(), generated3dModel.getId(), ioException.getMessage());
            }
        }

        try {
            Files.deleteIfExists(thumbnailPath(generated3dModel.getId()));
        } catch (IOException ioException) {
            log.warn("Could not delete the thumbnail of 3D model {}: {}", generated3dModel.getId(), ioException.getMessage());
        }
    }

    private Generated3dModel get(UUID modelId) {
        return generated3dModelRepository.findByIdAndUserId(modelId, userRequestContext.getUserId())
                .orElseThrow(() -> notFound(modelId));
    }

    private Generated3dModel require(UUID modelId) {
        return generated3dModelRepository.findById(modelId).orElseThrow(() -> notFound(modelId));
    }

    private static ResponseStatusException notFound(UUID modelId) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Generated 3D model not found: " + modelId);
    }
}
