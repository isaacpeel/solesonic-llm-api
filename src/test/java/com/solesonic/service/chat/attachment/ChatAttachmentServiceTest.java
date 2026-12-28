package com.solesonic.service.chat.attachment;

import com.solesonic.model.chat.attachment.ChatAttachment;
import com.solesonic.model.chat.attachment.ChatAttachmentIndexState;
import com.solesonic.model.chat.attachment.ChatAttachmentSummary;
import com.solesonic.repository.chat.ChatAttachmentRepository;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.ingestion.IngestedDocumentService;
import com.solesonic.service.rag.VectorStoreService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ChatAttachmentServiceTest {

    @Mock
    private ChatAttachmentRepository chatAttachmentRepository;

    @Mock
    private UserRequestContext userRequestContext;

    @Mock
    private VectorStoreService vectorStoreService;

    @Mock
    private IngestedDocumentService ingestedDocumentService;

    private ChatAttachmentService chatAttachmentService;

    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        chatAttachmentService = new ChatAttachmentService(
                chatAttachmentRepository,
                userRequestContext,
                vectorStoreService,
                ingestedDocumentService,
                Duration.ofHours(24));

        lenient().when(userRequestContext.getUserId()).thenReturn(userId);
        lenient().when(chatAttachmentRepository.save(any(ChatAttachment.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    private MockMultipartFile file(String contentType) {
        return new MockMultipartFile(
                "file", "screenshot.png", contentType, "not-really-an-image".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void stageAcceptsSupportedImageType() {
        ChatAttachmentSummary summary = chatAttachmentService.stage(file("image/png"), "a login screen");

        assertThat(summary.contentType()).isEqualTo("image/png");
        assertThat(summary.fileName()).isEqualTo("screenshot.png");
        assertThat(summary.description()).isEqualTo("a login screen");
    }

    @Test
    void stageRejectsUnsupportedContentType() {
        MockMultipartFile executable = file("application/x-msdownload");

        assertThatThrownBy(() -> chatAttachmentService.stage(executable, null))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(exception -> ((ResponseStatusException) exception).getStatusCode())
                .isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
    }

    @Test
    void stageAcceptsSupportedDocumentType() {
        ChatAttachmentSummary summary = chatAttachmentService.stage(file("application/pdf"), "the contract");

        assertThat(summary.contentType()).isEqualTo("application/pdf");
        assertThat(summary.indexed()).isFalse();
        assertThat(summary.extractionFailureReason()).isNull();
    }

    /**
     * The split decides which pass an attachment goes through, and each pass owns the SSE events for
     * the ids it is handed — so an id landing in neither set, or in both, is a client hang.
     */
    @Test
    void partitionSplitsImagesFromDocuments() {
        ChatAttachment image = attachment("image/png");
        ChatAttachment document = attachment("application/pdf");
        Set<UUID> attachmentIds = Set.of(image.getId(), document.getId());

        when(chatAttachmentRepository.findByIdInAndUserIdOrderByCreatedAsc(attachmentIds, userId))
                .thenReturn(List.of(image, document));

        ChatAttachmentService.AttachmentPartition partition =
                chatAttachmentService.partition(userId, attachmentIds);

        assertThat(partition.imageIds()).containsExactly(image.getId());
        assertThat(partition.documentIds()).containsExactly(document.getId());
    }

    /**
     * An id resolving to no row still has to be signalled, so it has to land in a bucket. It goes
     * with the images, which is where an unresolvable id was already reported from.
     */
    @Test
    void partitionKeepsAnUnresolvableIdWithTheImages() {
        UUID unknownAttachmentId = UUID.randomUUID();
        Set<UUID> attachmentIds = Set.of(unknownAttachmentId);

        when(chatAttachmentRepository.findByIdInAndUserIdOrderByCreatedAsc(attachmentIds, userId))
                .thenReturn(List.of());

        ChatAttachmentService.AttachmentPartition partition =
                chatAttachmentService.partition(userId, attachmentIds);

        assertThat(partition.imageIds()).containsExactly(unknownAttachmentId);
        assertThat(partition.documentIds()).isEmpty();
    }

    private ChatAttachment attachment(String contentType) {
        ChatAttachment chatAttachment = new ChatAttachment();
        chatAttachment.setId(UUID.randomUUID());
        chatAttachment.setUserId(userId);
        chatAttachment.setContentType(contentType);

        return chatAttachment;
    }

    @Test
    void stageRejectsMissingContentType() {
        MockMultipartFile noContentType = file(null);

        assertThatThrownBy(() -> chatAttachmentService.stage(noContentType, null))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(exception -> ((ResponseStatusException) exception).getStatusCode())
                .isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
    }

    @Test
    void stageNormalizesBlankDescriptionToNull() {
        ChatAttachmentSummary summary = chatAttachmentService.stage(file("image/jpeg"), "   ");

        assertThat(summary.description()).isNull();
    }

    @Test
    void bindSucceedsWhenEveryIdIsClaimed() {
        Set<UUID> attachmentIds = Set.of(UUID.randomUUID(), UUID.randomUUID());
        UUID chatId = UUID.randomUUID();
        UUID chatMessageId = UUID.randomUUID();

        when(chatAttachmentRepository.bind(anySet(), any(), any(), any())).thenReturn(2);

        chatAttachmentService.bind(userId, chatId, chatMessageId, attachmentIds);
    }

    @Test
    void bindFailsWhenAnIdWasAlreadyClaimed() {
        Set<UUID> attachmentIds = Set.of(UUID.randomUUID(), UUID.randomUUID());
        UUID chatId = UUID.randomUUID();
        UUID chatMessageId = UUID.randomUUID();

        when(chatAttachmentRepository.bind(anySet(), any(), any(), any())).thenReturn(1);

        assertThatThrownBy(() -> chatAttachmentService.bind(userId, chatId, chatMessageId, attachmentIds))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(exception -> ((ResponseStatusException) exception).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void bindIsANoOpWithoutAttachmentIds() {
        chatAttachmentService.bind(userId, UUID.randomUUID(), UUID.randomUUID(), null);
    }

    /**
     * Removing one document from a conversation must remove its {@code ingested_document} and
     * {@code status_history} rows too. Before this, the row outlived the attachment with no chunks
     * behind it and no listing that would ever surface it — a silent, permanent leak.
     */
    @Test
    void deleteAlsoClearsTheIngestedDocumentRow() {
        ChatAttachment document = attachment("application/pdf");

        when(chatAttachmentRepository.findByIdAndUserId(document.getId(), userId))
                .thenReturn(Optional.of(document));

        chatAttachmentService.delete(document.getId());

        verify(ingestedDocumentService).deleteByChatAttachmentId(document.getId());
        verify(vectorStoreService).deleteByChatAttachmentId(document.getId());
        verify(chatAttachmentRepository).delete(document);
    }

    /**
     * The same leak, in bulk. A deleted conversation takes every row its attachments opened, not
     * just its chunks.
     */
    @Test
    void deleteForChatAlsoClearsEveryIngestedDocumentRow() {
        UUID chatId = UUID.randomUUID();

        chatAttachmentService.deleteForChat(chatId);

        verify(ingestedDocumentService).deleteByChatId(chatId);
        verify(vectorStoreService).deleteByChatId(chatId);
        verify(chatAttachmentRepository).deleteByChatId(chatId);
    }

    /**
     * The same leak as {@link #deleteAlsoClearsTheIngestedDocumentRow}, at message scope: neither
     * {@code ingested_document} nor the vector store carries a {@code chatMessageId} to bulk-delete
     * by, so each attachment bound to the message is swept individually first.
     */
    @Test
    void deleteForChatMessageAlsoClearsEveryIngestedDocumentRow() {
        UUID chatMessageId = UUID.randomUUID();
        UUID firstAttachmentId = UUID.randomUUID();
        UUID secondAttachmentId = UUID.randomUUID();

        when(chatAttachmentRepository.findIdsByChatMessageId(chatMessageId))
                .thenReturn(List.of(firstAttachmentId, secondAttachmentId));

        chatAttachmentService.deleteForChatMessage(chatMessageId);

        verify(ingestedDocumentService).deleteByChatAttachmentId(firstAttachmentId);
        verify(vectorStoreService).deleteByChatAttachmentId(firstAttachmentId);
        verify(ingestedDocumentService).deleteByChatAttachmentId(secondAttachmentId);
        verify(vectorStoreService).deleteByChatAttachmentId(secondAttachmentId);
        verify(chatAttachmentRepository).deleteByChatMessageId(chatMessageId);
    }

    /**
     * The index lifecycle never shields an attachment from teardown: a detached one and one a worker
     * is indexing right now are swept exactly like any other. (A heal that loses this race cleans up
     * after itself — see {@code ChatDocumentIngestionServiceTest}.)
     */
    @Test
    void deleteSweepsDetachedAndMidHealAttachmentsLikeAnyOther() {
        ChatAttachment detached = attachment("application/pdf");
        detached.setIndexDetached(true);
        detached.setChunkCount(4);

        ChatAttachment leased = attachment("application/pdf");
        leased.setIndexClaimedAt(ZonedDateTime.now());

        for (ChatAttachment document : List.of(detached, leased)) {
            when(chatAttachmentRepository.findByIdAndUserId(document.getId(), userId))
                    .thenReturn(Optional.of(document));

            chatAttachmentService.delete(document.getId());

            verify(ingestedDocumentService).deleteByChatAttachmentId(document.getId());
            verify(vectorStoreService).deleteByChatAttachmentId(document.getId());
            verify(chatAttachmentRepository).delete(document);
        }
    }

    @Test
    void a3dModelIsAcceptedAndPassedOnButNeverADocumentToIndex() {
        assertThat(chatAttachmentService.stage(file("model/stl"), null).contentType()).isEqualTo("model/stl");
        ChatAttachment model = attachment("model/step");
        when(chatAttachmentRepository.findByIdInAndUserIdOrderByCreatedAsc(Set.of(model.getId()), userId)).thenReturn(List.of(model));
        UUID chatId = UUID.randomUUID();
        when(chatAttachmentRepository.findIndexStatesByChatId(chatId)).thenReturn(List.of(new ChatAttachmentIndexState(model.getId(), userId,
                chatId, "model/step", 10, null, null, false, null, null)));

        assertThat(chatAttachmentService.partition(userId, Set.of(model.getId())).documentIds()).containsExactly(model.getId());
        assertThat(chatAttachmentService.documentIndexStates(chatId)).isEmpty();
    }

    @Test
    void documentIndexStatesLeavesImagesOut() {
        UUID chatId = UUID.randomUUID();
        ChatAttachmentIndexState image = new ChatAttachmentIndexState(UUID.randomUUID(), userId, chatId,
                "image/png", 10, null, null, false, null, null);
        ChatAttachmentIndexState document = new ChatAttachmentIndexState(UUID.randomUUID(), userId, chatId,
                "application/pdf", 10, 3, null, false, null, null);

        when(chatAttachmentRepository.findIndexStatesByChatId(chatId)).thenReturn(List.of(image, document));

        assertThat(chatAttachmentService.documentIndexStates(chatId)).containsExactly(document);
    }

    @Test
    void claimIndexingReportsWhetherThisCallerWon() {
        UUID attachmentId = UUID.randomUUID();
        ZonedDateTime now = ZonedDateTime.now();

        when(chatAttachmentRepository.claimIndexingNeverAttempted(attachmentId, now, now.minusMinutes(15))).thenReturn(1, 0);

        assertThat(chatAttachmentService.claimIndexing(attachmentId, now, now.minusMinutes(15), null)).isTrue();
        assertThat(chatAttachmentService.claimIndexing(attachmentId, now, now.minusMinutes(15), null)).isFalse();
    }

    @Test
    void deleteForChatMessageIsANoOpWithoutAttachments() {
        UUID chatMessageId = UUID.randomUUID();

        when(chatAttachmentRepository.findIdsByChatMessageId(chatMessageId)).thenReturn(List.of());

        chatAttachmentService.deleteForChatMessage(chatMessageId);

        verify(ingestedDocumentService, never()).deleteByChatAttachmentId(any());
        verify(vectorStoreService, never()).deleteByChatAttachmentId(any());
        verify(chatAttachmentRepository).deleteByChatMessageId(chatMessageId);
    }

    @Test
    void getReadableUsesTheReadLookupSoSeatedParticipantsCanOpenAnAttachment() {
        UUID attachmentId = UUID.randomUUID();
        ChatAttachment chatAttachment = new ChatAttachment();
        when(chatAttachmentRepository.findReadableByIdAndUserId(attachmentId, userId)).thenReturn(Optional.of(chatAttachment));

        assertThat(chatAttachmentService.getReadable(attachmentId)).isSameAs(chatAttachment);
        verify(chatAttachmentRepository, never()).findByIdAndUserId(any(), any());
    }

    @Test
    void getReadableIsNotFoundWhenTheCallerMayNotRead() {
        UUID attachmentId = UUID.randomUUID();
        when(chatAttachmentRepository.findReadableByIdAndUserId(attachmentId, userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> chatAttachmentService.getReadable(attachmentId))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(exception -> ((ResponseStatusException) exception).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void deleteStaysWithTheUploader() {
        UUID attachmentId = UUID.randomUUID();
        when(chatAttachmentRepository.findByIdAndUserId(attachmentId, userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> chatAttachmentService.delete(attachmentId)).isInstanceOf(ResponseStatusException.class);
        verify(chatAttachmentRepository, never()).findReadableByIdAndUserId(any(), any());
        verify(chatAttachmentRepository, never()).delete(any());
    }

    @Test
    void allStagedForIsTrueOnlyWhenEveryIdIsTheUsersOwnStagedOne() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        when(chatAttachmentRepository.countStagedByIdInAndUserId(Set.of(first, second), userId)).thenReturn(2L);
        when(chatAttachmentRepository.countStagedByIdInAndUserId(Set.of(first), userId)).thenReturn(0L);

        assertThat(chatAttachmentService.allStagedFor(userId, Set.of(first, second))).isTrue();
        assertThat(chatAttachmentService.allStagedFor(userId, Set.of(first))).isFalse();
        assertThat(chatAttachmentService.allStagedFor(userId, Set.of())).isTrue();
        assertThat(chatAttachmentService.allStagedFor(userId, null)).isTrue();
    }
}
