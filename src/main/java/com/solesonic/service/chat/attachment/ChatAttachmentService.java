package com.solesonic.service.chat.attachment;

import com.solesonic.model.chat.attachment.ChatAttachment;
import com.solesonic.model.chat.attachment.ChatAttachmentDescription;
import com.solesonic.model.chat.attachment.ChatAttachmentIndexState;
import com.solesonic.model.chat.attachment.ChatAttachmentSummary;
import com.solesonic.model.chat.attachment.ExtractionFailureReason;
import com.solesonic.model.chat.attachment.VisionFailureReason;
import com.solesonic.model.model3d.Model3dFormat;
import com.solesonic.repository.chat.ChatAttachmentRepository;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.ingestion.IngestedDocumentService;
import com.solesonic.service.rag.VectorStoreService;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class ChatAttachmentService {
    private static final Logger log = LoggerFactory.getLogger(ChatAttachmentService.class);

    /**
     * Images are described by the vision model and reach the chat model as prose.
     */
    static final Set<String> IMAGE_CONTENT_TYPES = Set.of(
            "image/png",
            "image/jpeg",
            "image/gif",
            "image/webp");

    /**
     * Documents are extracted to text, split, embedded, and reached through retrieval instead.
     * Every type here is one the readers already wired into {@code DocumentService} can parse — the
     * PDF reader, or Tika for the rest — so widening this set is most of what it takes to accept a
     * new format.
     */
    static final Set<String> DOCUMENT_CONTENT_TYPES = Set.of(
            "application/pdf",
            "text/plain",
            "text/markdown",
            "text/html",
            "text/csv",
            "text/xml",
            "application/xml",
            "application/json",
            "application/rtf",
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-excel",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-powerpoint",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/vnd.oasis.opendocument.text",
            "application/vnd.oasis.opendocument.spreadsheet");

    /**
     * 3D models are neither described nor indexed: the 3D printing expert has them changed.
     */
    static final Set<String> MODEL_3D_CONTENT_TYPES = Arrays.stream(Model3dFormat.values())
            .map(Model3dFormat::contentType)
            .collect(Collectors.toUnmodifiableSet());

    static final Set<String> ACCEPTED_CONTENT_TYPES = acceptedContentTypes();

    private static Set<String> acceptedContentTypes() {
        Set<String> accepted = new HashSet<>(IMAGE_CONTENT_TYPES);
        accepted.addAll(DOCUMENT_CONTENT_TYPES);
        accepted.addAll(MODEL_3D_CONTENT_TYPES);

        return Set.copyOf(accepted);
    }

    /**
     * Which of the two passes an attachment belongs to. Decided on the stored content type rather
     * than the file name, which is client-supplied and proves nothing.
     */
    public static boolean isImage(String contentType) {
        return contentType != null && IMAGE_CONTENT_TYPES.contains(contentType.toLowerCase());
    }

    public static boolean isModel3d(String contentType) {
        return contentType != null && MODEL_3D_CONTENT_TYPES.contains(contentType.toLowerCase());
    }

    /**
     * Whether it is one to extract and index: all that is neither an image nor a 3D model.
     */
    public static boolean isDocument(String contentType) {
        return !isImage(contentType) && !isModel3d(contentType);
    }

    private final ChatAttachmentRepository chatAttachmentRepository;
    private final UserRequestContext userRequestContext;
    private final VectorStoreService vectorStoreService;
    private final IngestedDocumentService ingestedDocumentService;
    private final Duration stagedTtl;

    public ChatAttachmentService(ChatAttachmentRepository chatAttachmentRepository,
                                 UserRequestContext userRequestContext,
                                 VectorStoreService vectorStoreService,
                                 IngestedDocumentService ingestedDocumentService,
                                 @Value("${solesonic.llm.attachment.staged-ttl:PT24H}") Duration stagedTtl) {
        this.chatAttachmentRepository = chatAttachmentRepository;
        this.userRequestContext = userRequestContext;
        this.vectorStoreService = vectorStoreService;
        this.ingestedDocumentService = ingestedDocumentService;
        this.stagedTtl = stagedTtl;
    }

    @Transactional
    public ChatAttachmentSummary stage(MultipartFile file, String description) {
        String contentType = file.getContentType();

        if (contentType == null || !ACCEPTED_CONTENT_TYPES.contains(contentType.toLowerCase())) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    "Unsupported attachment content type: " + contentType);
        }

        UUID userId = userRequestContext.getUserId();

        log.info("Staging attachment for user {}", userId);

        ChatAttachment chatAttachment = new ChatAttachment();
        chatAttachment.setUserId(userId);
        chatAttachment.setFileName(file.getOriginalFilename());
        chatAttachment.setDescription(StringUtils.trimToNull(description));
        chatAttachment.setContentType(contentType.toLowerCase());
        chatAttachment.setFileData(fileData(file));
        chatAttachment.setFileSizeBytes(file.getSize());
        chatAttachment.setCreated(ZonedDateTime.now());

        ChatAttachment staged = chatAttachmentRepository.save(chatAttachment);

        return summary(staged);
    }

    @Transactional(readOnly = true)
    public ChatAttachment get(UUID attachmentId) {
        return getOwned(attachmentId, userRequestContext.getUserId());
    }

    /**
     * {@link #get} for a caller that has no request-scoped user: the broker endpoint, whose user is its token's
     * subject.
     */
    @Transactional(readOnly = true)
    public ChatAttachment getOwned(UUID attachmentId, UUID userId) {
        return chatAttachmentRepository.findByIdAndUserId(attachmentId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Attachment not found: " + attachmentId));
    }

    /**
     * {@link #get} for reading: also the attachments of a shared conversation, to the people seated in
     * it. Only the get and download endpoints use this; deleting stays with the uploader.
     */
    @Transactional(readOnly = true)
    public ChatAttachment getReadable(UUID attachmentId) {
        UUID userId = userRequestContext.getUserId();

        return chatAttachmentRepository.findReadableByIdAndUserId(attachmentId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Attachment not found: " + attachmentId));
    }

    /**
     * Whether every id is one of the user's own staged attachments, which is what a send may attach.
     * Not request-scoped, like {@link #bind}.
     */
    @Transactional(readOnly = true)
    public boolean allStagedFor(UUID userId, Set<UUID> attachmentIds) {
        if (CollectionUtils.isEmpty(attachmentIds)) {
            return true;
        }

        return chatAttachmentRepository.countStagedByIdInAndUserId(attachmentIds, userId) == attachmentIds.size();
    }

    @Transactional
    public void delete(UUID attachmentId) {
        ChatAttachment chatAttachment = get(attachmentId);

        log.info("Deleting attachment {}", attachmentId);

        //An indexed document also has an ingested_document row, which nothing lists and nothing
        //else would ever clean up. Asked for unconditionally: a row left FAILED or mid-ingest has
        //no chunk count to test against, and it is exactly the row that would be left behind.
        ingestedDocumentService.deleteByChatAttachmentId(attachmentId);

        //A document's chunks live in the vector store, which has no foreign key to cascade from.
        //Left behind they would keep answering questions about a document the user just removed.
        //Still its own sweep after the row: it also reaches chunks with no row behind them.
        vectorStoreService.deleteByChatAttachmentId(attachmentId);

        chatAttachmentRepository.delete(chatAttachment);
    }

    @Transactional(readOnly = true)
    public List<ChatAttachmentSummary> forChat(UUID chatId) {
        return chatAttachmentRepository.findSummariesByChatId(chatId);
    }

    /**
     * The user's files on the newest message of a chat that has any, in upload order.
     */
    @Transactional(readOnly = true)
    public List<ChatAttachmentSummary> latestForChat(UUID chatId, UUID userId) {
        return chatAttachmentRepository.findLatestSummariesByChatIdAndUserId(chatId, userId);
    }

    /**
     * The summaries of the given attachments of one chat, for a message that has just been bound to them.
     */
    @Transactional(readOnly = true)
    public List<ChatAttachmentSummary> forChatAndIds(UUID chatId, Set<UUID> attachmentIds) {
        return chatAttachmentRepository.findSummariesByChatIdAndIdIn(chatId, attachmentIds);
    }

    /**
     * Discards every attachment of a conversation that is being deleted.
     * <p>
     * Not user-scoped, unlike {@link #delete(UUID)}: the caller has already established that the
     * conversation is theirs, and an attachment reaches a chat only by being bound to a message of
     * it. It joins the caller's transaction so that a chat, its images, and the
     * {@code ingested_document} rows its documents opened go together or not at all.
     */
    @Transactional
    public void deleteForChat(UUID chatId) {
        ingestedDocumentService.deleteByChatId(chatId);

        vectorStoreService.deleteByChatId(chatId);

        int deleted = chatAttachmentRepository.deleteByChatId(chatId);

        if (deleted > 0) {
            log.info("Deleted {} attachment(s) of chat {}", deleted, chatId);
        }
    }

    /**
     * Discards every attachment bound to one message that is being deleted.
     * <p>
     * Not user-scoped, unlike {@link #delete(UUID)}: the caller has already established that the
     * message's chat is theirs. Each attachment's {@code ingested_document} row and vector chunks
     * are swept individually first, the same way {@link #delete(UUID)} does for one attachment —
     * neither carries a {@code chatMessageId} to bulk-delete by, only {@code chatAttachmentId} and
     * {@code chatId}.
     */
    @Transactional
    public void deleteForChatMessage(UUID chatMessageId) {
        List<UUID> attachmentIds = chatAttachmentRepository.findIdsByChatMessageId(chatMessageId);

        for (UUID attachmentId : attachmentIds) {
            ingestedDocumentService.deleteByChatAttachmentId(attachmentId);
            vectorStoreService.deleteByChatAttachmentId(attachmentId);
        }

        int deleted = chatAttachmentRepository.deleteByChatMessageId(chatMessageId);

        if (deleted > 0) {
            log.info("Deleted {} attachment(s) of chat message {}", deleted, chatMessageId);
        }
    }

    /**
     * Loads the attachments named by one send, image bytes included, so they can be described.
     * <p>
     * {@code userId} is a parameter rather than read from {@link UserRequestContext} for the same
     * reason it is on {@link #bind}: this runs on a {@code boundedElastic} thread with no request
     * scope bound.
     */
    @Transactional(readOnly = true)
    public List<ChatAttachment> attachments(UUID userId, Set<UUID> attachmentIds) {
        if (CollectionUtils.isEmpty(attachmentIds)) {
            return List.of();
        }

        return chatAttachmentRepository.findByIdInAndUserIdOrderByCreatedAsc(attachmentIds, userId);
    }

    /**
     * Splits the ids named by one send into the two passes that handle them: images are described by
     * the vision model, everything else is extracted and indexed for retrieval.
     * <p>
     * Each pass guarantees exactly one {@code attachment} SSE event per id it is given, so the two
     * sets must be disjoint and must together cover every requested id — a client cannot tell a
     * missing event from a failure.
     * <p>
     * A 3D model goes with the documents, whose pass signals it without reading it.
     * <p>
     * An id that resolves to no row lands in {@code imageIds}. It has to land somewhere to be
     * signalled at all, and that is where an unresolvable id was already reported from before
     * documents existed.
     * <p>
     * Not {@code @Transactional}: it is a single read, and it is called from {@code PromptService}
     * on the reactive path, where holding a transaction open buys nothing and costs a pooled
     * connection.
     */
    public AttachmentPartition partition(UUID userId, Set<UUID> attachmentIds) {
        if (CollectionUtils.isEmpty(attachmentIds)) {
            return new AttachmentPartition(Set.of(), Set.of());
        }

        //Starting from every requested id, rather than from the rows, is what puts an id that
        //resolved to nothing on the image side without needing a separate pass to find them.
        Set<UUID> imageIds = new LinkedHashSet<>(attachmentIds);
        Set<UUID> documentIds = new LinkedHashSet<>();

        for (ChatAttachment attachment : chatAttachmentRepository
                .findByIdInAndUserIdOrderByCreatedAsc(attachmentIds, userId)) {
            if (isImage(attachment.getContentType())) {
                continue;
            }

            imageIds.remove(attachment.getId());
            documentIds.add(attachment.getId());
        }

        return new AttachmentPartition(imageIds, documentIds);
    }

    /**
     * @param imageIds    ids to describe with the vision model, plus any id that resolved to no row
     * @param documentIds ids to extract and index for retrieval
     */
    public record AttachmentPartition(Set<UUID> imageIds, Set<UUID> documentIds) {
    }

    /**
     * Records the generated description in its own short transaction. The vision call that produced
     * it takes seconds, and must not be made inside a transaction holding a pooled connection.
     */
    @Transactional
    public void saveVisionDescription(UUID attachmentId, String visionDescription, String visionModel) {
        chatAttachmentRepository.findById(attachmentId).ifPresent(chatAttachment -> {
            chatAttachment.setVisionDescription(visionDescription);
            chatAttachment.setVisionModel(visionModel);
            chatAttachment.setVisionFailureReason(null);

            chatAttachmentRepository.save(chatAttachment);
        });
    }

    /**
     * Records why an image was left undescribed, so history can explain itself long after the SSE
     * frame that carried the same reason is gone.
     * <p>
     * The description stays null, which is what keeps the work retryable: a later turn naming the
     * same attachment tries again rather than trusting this row.
     */
    @Transactional
    public void saveVisionFailure(UUID attachmentId, VisionFailureReason visionFailureReason) {
        chatAttachmentRepository.findById(attachmentId).ifPresent(chatAttachment -> {
            chatAttachment.setVisionFailureReason(visionFailureReason);

            chatAttachmentRepository.save(chatAttachment);
        });
    }

    /**
     * Records how many chunks a document was indexed as, in its own short transaction for the same
     * reason {@link #saveVisionDescription} is: the extraction and embedding that produced them run
     * for seconds and must not hold a pooled connection.
     */
    @Transactional
    public void saveChunkCount(UUID attachmentId, int chunkCount) {
        chatAttachmentRepository.findById(attachmentId).ifPresent(chatAttachment -> {
            chatAttachment.setChunkCount(chunkCount);
            chatAttachment.setExtractionFailureReason(null);

            chatAttachmentRepository.save(chatAttachment);
        });
    }

    /**
     * Records why a document was left unindexed. {@code chunkCount} stays null, which is what keeps
     * the work retryable: a later turn naming the same attachment tries again rather than trusting
     * this row.
     */
    @Transactional
    public void saveExtractionFailure(UUID attachmentId, ExtractionFailureReason extractionFailureReason) {
        chatAttachmentRepository.findById(attachmentId).ifPresent(chatAttachment -> {
            chatAttachment.setExtractionFailureReason(extractionFailureReason);

            chatAttachmentRepository.save(chatAttachment);
        });
    }

    /**
     * The index lifecycle of one attachment, without its bytes — read fresh, because the entity a
     * caller loaded at the start of a turn may already be stale.
     */
    @Transactional(readOnly = true)
    public Optional<ChatAttachmentIndexState> indexState(UUID attachmentId) {
        return chatAttachmentRepository.findIndexState(attachmentId);
    }

    /**
     * The index lifecycle of every document attachment of one conversation, images and 3D models excluded.
     */
    @Transactional(readOnly = true)
    public List<ChatAttachmentIndexState> documentIndexStates(UUID chatId) {
        return chatAttachmentRepository.findIndexStatesByChatId(chatId).stream()
                .filter(state -> isDocument(state.contentType()))
                .toList();
    }

    /**
     * Every document attachment, in any conversation, that claims to be indexed and has not left its
     * conversation.
     */
    @Transactional(readOnly = true)
    public List<ChatAttachmentIndexState> documentsClaimingIndexed() {
        return chatAttachmentRepository.findClaimingIndexed().stream()
                .filter(state -> isDocument(state.contentType()))
                .toList();
    }

    /**
     * The whole row, bytes included, for an attachment about to be indexed.
     */
    @Transactional(readOnly = true)
    public Optional<ChatAttachment> forIndexing(UUID attachmentId) {
        return chatAttachmentRepository.findById(attachmentId);
    }

    /**
     * Takes the indexing lease in its own short transaction, so it is visible to every other worker
     * the moment this returns.
     *
     * @param now                 the lease token; release and the final writes match on it
     * @param staleBefore         a lease taken before this is treated as abandoned and may be taken over
     * @param observedAttemptedAt the {@code indexAttemptedAt} the caller's decision was based on
     * @return whether this caller now holds the lease
     */
    @Transactional
    public boolean claimIndexing(UUID attachmentId,
                                 ZonedDateTime now,
                                 ZonedDateTime staleBefore,
                                 ZonedDateTime observedAttemptedAt) {
        int claimed = observedAttemptedAt == null
                ? chatAttachmentRepository.claimIndexingNeverAttempted(attachmentId, now, staleBefore)
                : chatAttachmentRepository.claimIndexing(attachmentId, now, staleBefore, observedAttemptedAt);

        return claimed == 1;
    }

    /**
     * Releases the lease if it is still {@code claimedAt}'s; a no-op for a lease already taken over.
     */
    @Transactional
    public void releaseIndexing(UUID attachmentId, ZonedDateTime claimedAt) {
        chatAttachmentRepository.releaseIndexing(attachmentId, claimedAt);
    }

    /**
     * @return false when the lease was taken over meanwhile, in which case nothing was written
     */
    @Transactional
    public boolean saveChunkCountUnderLease(UUID attachmentId, int chunkCount, ZonedDateTime claimedAt) {
        return chatAttachmentRepository.saveChunkCountUnderLease(attachmentId, chunkCount, claimedAt) == 1;
    }

    @Transactional
    public void saveExtractionFailureUnderLease(UUID attachmentId,
                                                ExtractionFailureReason extractionFailureReason,
                                                ZonedDateTime claimedAt) {
        chatAttachmentRepository.saveExtractionFailureUnderLease(attachmentId, extractionFailureReason, claimedAt);
    }

    /**
     * Descriptions of every described attachment bound to a chat, for replaying image context into
     * earlier turns of the conversation.
     */
    @Transactional(readOnly = true)
    public List<ChatAttachmentDescription> descriptions(UUID chatId) {
        return chatAttachmentRepository.findDescriptionsByChatId(chatId);
    }

    /**
     * The images among {@code attachmentIds} bound to {@code chatId}, without their bytes: enough to
     * name them to the model without describing them.
     */
    @Transactional(readOnly = true)
    public List<ChatAttachmentSummary> imageSummaries(UUID chatId, Set<UUID> attachmentIds) {
        if (CollectionUtils.isEmpty(attachmentIds)) {
            return List.of();
        }

        return chatAttachmentRepository.findSummariesByChatIdAndIdIn(chatId, attachmentIds)
                .stream()
                .filter(summary -> isImage(summary.contentType()))
                .toList();
    }

    /**
     * Every image of the conversation with no stored description, for naming in replayed history.
     */
    @Transactional(readOnly = true)
    public List<ChatAttachmentSummary> undescribedImages(UUID chatId) {
        return chatAttachmentRepository.findSummariesByChatId(chatId)
                .stream()
                .filter(summary -> isImage(summary.contentType()) && !summary.described())
                .toList();
    }

    /**
     * Claims the given staged attachments for a chat message. The conditional update is the
     * authoritative check: an id that does not exist, belongs to another user, or is already
     * bound simply will not match, and the short row count fails the whole turn.
     * <p>
     * {@code userId} is a parameter rather than read from {@link UserRequestContext} because
     * this runs on a {@code boundedElastic} thread where the request scope is not bound.
     */
    public void bind(UUID userId, UUID chatId, UUID chatMessageId, Set<UUID> attachmentIds) {
        if (CollectionUtils.isEmpty(attachmentIds)) {
            return;
        }

        log.info("Binding {} attachment(s) to chat message {}", attachmentIds.size(), chatMessageId);

        int bound = chatAttachmentRepository.bind(attachmentIds, userId, chatId, chatMessageId);

        if (bound != attachmentIds.size()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Attachments could not be bound, expected " + attachmentIds.size() + " but claimed " + bound);
        }
    }

    @SuppressWarnings("UnusedReturnValue")
    @Transactional
    public int sweepStaged() {
        ZonedDateTime cutoff = ZonedDateTime.now().minus(stagedTtl);

        int deleted = chatAttachmentRepository.deleteStagedOlderThan(cutoff);

        if (deleted > 0) {
            log.info("Swept {} staged attachment(s) older than {}", deleted, cutoff);
        }

        return deleted;
    }

    private byte[] fileData(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException ioException) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Could not read uploaded attachment", ioException);
        }
    }

    private ChatAttachmentSummary summary(ChatAttachment chatAttachment) {
        return new ChatAttachmentSummary(
                chatAttachment.getId(),
                chatAttachment.getChatMessageId(),
                chatAttachment.getFileName(),
                chatAttachment.getDescription(),
                chatAttachment.getContentType(),
                chatAttachment.getFileSizeBytes(),
                chatAttachment.getVisionDescription() != null,
                chatAttachment.getVisionFailureReason(),
                chatAttachment.getChunkCount() != null,
                chatAttachment.getExtractionFailureReason());
    }
}
