package com.solesonic.service.etl;

import com.solesonic.exception.llm.LlmKeyMissingException;
import com.solesonic.exception.rag.DocumentReadException;
import com.solesonic.model.chat.attachment.ChatAttachment;
import com.solesonic.model.document.DocumentSource;
import com.solesonic.model.ingestion.DocumentStatus;
import com.solesonic.model.ingestion.IngestedDocument;
import com.solesonic.repository.chat.ChatAttachmentRepository;
import com.solesonic.model.rag.DocumentPrincipal;
import com.solesonic.model.rag.GrantKind;
import com.solesonic.service.ingestion.DocumentEntitlementService;
import com.solesonic.service.ingestion.IngestedDocumentService;
import com.solesonic.service.llm.UserLlmKeyService;
import com.solesonic.service.rag.VectorStoreService;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSFloat;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.document.Document;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.solesonic.model.rag.RetrievalMetadata.CHAT_ATTACHMENT_ID;
import static com.solesonic.model.rag.RetrievalMetadata.CHAT_ID;
import static com.solesonic.model.rag.RetrievalMetadata.ENTITLEMENTS;
import static com.solesonic.model.rag.RetrievalMetadata.FILE_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DocumentServiceTest {

    private static final String CHAT_FILE_NAME = "notes.txt";

    @Mock
    private VectorStoreService vectorStoreService;

    @Mock
    private EtlService etlService;

    @Mock
    private IngestedDocumentService ingestedDocumentService;

    @Mock
    private UriContentFetcher uriContentFetcher;

    @Mock
    private ChatAttachmentRepository chatAttachmentRepository;

    @Mock
    private DocumentEntitlementService documentEntitlementService;

    @Mock
    private UserLlmKeyService userLlmKeyService;

    private DocumentService documentService;

    @BeforeEach
    void beforeEach() {
        documentService = spy(new DocumentService(vectorStoreService, etlService, ingestedDocumentService,
                uriContentFetcher, chatAttachmentRepository, documentEntitlementService, userLlmKeyService));
        lenient().doReturn(List.of(new Document("raw text"))).when(documentService).read(any(Resource.class), anyString());
    }

    /**
     * Chunks are stamped from the grant rows, never from anything the row itself carries, so a test
     * that wants a document embedded has to say what it is granted to. That is the point of the
     * change: there is no scope column left to infer an audience from.
     */
    private void grantedTo(UUID ingestedDocumentId, DocumentPrincipal principal) {
        when(documentEntitlementService.retrievalKeys(ingestedDocumentId))
                .thenReturn(List.of(principal.key()));
    }

    /**
     * The bytes of an ordinary document now live on {@code ingested_document_content} rather than on
     * the row, so a queued ingest reads them through the service instead of off the entity.
     */
    private void storedContent(UUID ingestedDocumentId) {
        when(ingestedDocumentService.content(ingestedDocumentId))
                .thenReturn(Optional.of("hello".getBytes()));
    }

    private static Resource resource() {
        return new ByteArrayResource("hello".getBytes()) {
            @Override
            public String getFilename() {
                return CHAT_FILE_NAME;
            }
        };
    }

    /**
     * The row a chat attachment is ingested against: {@code CHAT} scope, an owner, the two entity
     * metadata keys {@code IngestedDocumentService.beginChatIngestion} writes, and — deliberately —
     * no file bytes of its own.
     */
    private static IngestedDocument chatIngestedDocument(UUID ingestedDocumentId,
                                                         UUID chatId,
                                                         UUID chatAttachmentId) {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put(IngestedDocument.ORIGINAL_FILE_NAME, CHAT_FILE_NAME);
        metadata.put(IngestedDocument.CHAT_ID, chatId.toString());
        metadata.put(IngestedDocument.CHAT_ATTACHMENT_ID, chatAttachmentId.toString());

        IngestedDocument ingestedDocument = new IngestedDocument();
        ingestedDocument.setId(ingestedDocumentId);
        ingestedDocument.setDocumentStatus(DocumentStatus.IN_PROGRESS);
        ingestedDocument.setDocumentSource(DocumentSource.CHAT);
        ingestedDocument.setContentType(MediaType.TEXT_PLAIN_VALUE);
        ingestedDocument.setFileName(CHAT_FILE_NAME);
        ingestedDocument.setMetadata(metadata);
        ingestedDocument.setCreated(ZonedDateTime.now());
        ingestedDocument.setUpdated(ZonedDateTime.now());

        return ingestedDocument;
    }

    /**
     * A chat attachment now runs the same status-tracked pipeline the queued path does, and its
     * chunks carry {@code INGESTED_DOCUMENT_ID} like every other scope's do — the four chat keys are
     * read off the row rather than handed in by the caller.
     */
    @Test
    void test_resourceToVectorStore_resource_and_id_stamps_chat_metadata_and_returns_chunk_count() {
        UUID ingestedDocumentId = UUID.randomUUID();
        UUID chatId = UUID.randomUUID();
        UUID chatAttachmentId = UUID.randomUUID();

        IngestedDocument ingestedDocument =
                chatIngestedDocument(ingestedDocumentId, chatId, chatAttachmentId);
        when(ingestedDocumentService.get(ingestedDocumentId)).thenReturn(ingestedDocument);
        grantedTo(ingestedDocumentId, DocumentPrincipal.chat(chatId));

        Document chunkOne = new Document("chunk one");
        Document chunkTwo = new Document("chunk two");
        when(etlService.prepare(anyList(), eq(ingestedDocument))).thenReturn(List.of(chunkOne, chunkTwo));

        int chunkCount = documentService.resourceToVectorStore(resource(), ingestedDocumentId);

        assertThat(chunkCount).isEqualTo(2);

        for (Document chunk : List.of(chunkOne, chunkTwo)) {
            assertThat(chunk.getMetadata())
                    .containsEntry(ENTITLEMENTS, List.of("chat:" + chatId))
                    .containsEntry(DocumentService.INGESTED_DOCUMENT_ID, ingestedDocumentId)
                    .containsEntry(CHAT_ID, chatId.toString())
                    .containsEntry(CHAT_ATTACHMENT_ID, chatAttachmentId.toString())
                    .containsEntry(FILE_NAME, CHAT_FILE_NAME);
        }

        verify(etlService).prepare(anyList(), eq(ingestedDocument));
        verify(etlService, never()).prepare(anyList());
        verify(vectorStoreService).save(List.of(chunkOne, chunkTwo));
        verify(ingestedDocumentService).update(ingestedDocument, DocumentStatus.COMPLETED);
    }

    /**
     * The bytes come from the parameter, never from the row. A chat row's {@code fileData} is empty
     * on purpose — the attachment already holds the only copy — so reading the row instead would
     * extract nothing at all.
     */
    @Test
    void test_resourceToVectorStore_resource_and_id_reads_the_passed_resource_not_the_empty_row_bytes() {
        UUID ingestedDocumentId = UUID.randomUUID();

        IngestedDocument ingestedDocument = chatIngestedDocument(ingestedDocumentId, UUID.randomUUID(), UUID.randomUUID());
        when(ingestedDocumentService.get(ingestedDocumentId)).thenReturn(ingestedDocument);
        when(etlService.prepare(anyList(), eq(ingestedDocument))).thenReturn(List.of(new Document("chunk")));
        grantedTo(ingestedDocumentId, DocumentPrincipal.chat(UUID.randomUUID()));

        Resource resource = resource();

        documentService.resourceToVectorStore(resource, ingestedDocumentId);

        ArgumentCaptor<Resource> resourceCaptor = ArgumentCaptor.forClass(Resource.class);
        verify(documentService).read(resourceCaptor.capture(), eq(MediaType.TEXT_PLAIN_VALUE));

        assertThat(resourceCaptor.getValue()).isSameAs(resource);
    }

    /**
     * The caller's {@code DOCUMENT_UNREADABLE} branch depends on this exception type surviving, and
     * the row may not be left on {@code IN_PROGRESS} forever now that one exists.
     */
    @Test
    void test_resourceToVectorStore_resource_and_id_marks_failed_and_throws_when_no_chunks_produced() {
        UUID ingestedDocumentId = UUID.randomUUID();

        IngestedDocument ingestedDocument = chatIngestedDocument(ingestedDocumentId, UUID.randomUUID(), UUID.randomUUID());
        when(ingestedDocumentService.get(ingestedDocumentId)).thenReturn(ingestedDocument);
        when(etlService.prepare(anyList(), eq(ingestedDocument))).thenReturn(List.of());

        assertThatThrownBy(() -> documentService.resourceToVectorStore(resource(), ingestedDocumentId))
                .isInstanceOf(DocumentReadException.class);

        verify(ingestedDocumentService).update(ingestedDocument, DocumentStatus.FAILED);
        verify(ingestedDocumentService, never()).update(ingestedDocument, DocumentStatus.COMPLETED);
        verifyNoInteractions(vectorStoreService);
    }

    /**
     * A chat chunk is deleted by its {@code chatAttachmentId}. Stamping a null there would write a
     * chunk that {@code VectorStoreService.deleteByChatAttachmentId} can never match, so a document
     * the user removed would keep answering questions — the ingestion has to fail instead.
     */
    @Test
    void test_resourceToVectorStore_resource_and_id_refuses_a_chat_row_missing_its_chat_ids() {
        UUID ingestedDocumentId = UUID.randomUUID();

        IngestedDocument ingestedDocument = chatIngestedDocument(ingestedDocumentId, UUID.randomUUID(), UUID.randomUUID());
        ingestedDocument.setMetadata(new HashMap<>());

        when(ingestedDocumentService.get(ingestedDocumentId)).thenReturn(ingestedDocument);
        when(etlService.prepare(anyList(), eq(ingestedDocument))).thenReturn(List.of(new Document("chunk")));

        // Granted, so the refusal below is the missing attachment id rather than a missing grant.
        grantedTo(ingestedDocumentId, DocumentPrincipal.chat(UUID.randomUUID()));

        assertThatThrownBy(() -> documentService.resourceToVectorStore(resource(), ingestedDocumentId))
                .isInstanceOf(IllegalStateException.class);

        verify(ingestedDocumentService).update(ingestedDocument, DocumentStatus.FAILED);
        verifyNoInteractions(vectorStoreService);
    }

    /**
     * Anything else is the caller's {@code EMBEDDING_UNAVAILABLE} branch, and reaches it unwrapped.
     */
    @Test
    void test_resourceToVectorStore_resource_and_id_marks_failed_and_rethrows_a_runtime_exception() {
        UUID ingestedDocumentId = UUID.randomUUID();

        IngestedDocument ingestedDocument = chatIngestedDocument(ingestedDocumentId, UUID.randomUUID(), UUID.randomUUID());
        when(ingestedDocumentService.get(ingestedDocumentId)).thenReturn(ingestedDocument);

        RuntimeException embeddingFailure = new RuntimeException("vector store unavailable");
        when(etlService.prepare(anyList(), eq(ingestedDocument))).thenThrow(embeddingFailure);

        assertThatThrownBy(() -> documentService.resourceToVectorStore(resource(), ingestedDocumentId))
                .isSameAs(embeddingFailure);

        verify(ingestedDocumentService).update(ingestedDocument, DocumentStatus.FAILED);
        verifyNoInteractions(vectorStoreService);
    }

    /**
     * The queued path is where a refreshed chat attachment comes back through, and the row it finds
     * has no bytes of its own — beginChatIngestion leaves fileData empty because the attachment
     * holds the only copy. Reading the row as-is would extract nothing and mark the document
     * COMPLETED with zero chunks, which is the same shape as a document that silently stopped
     * working.
     */
    @Test
    void test_resourceToVectorStore_uuid_rereads_an_attachment_sourced_chat_row_from_its_attachment() {
        UUID ingestedDocumentId = UUID.randomUUID();
        UUID chatAttachmentId = UUID.randomUUID();

        IngestedDocument ingestedDocument = chatIngestedDocument(ingestedDocumentId, UUID.randomUUID(), chatAttachmentId);

        ChatAttachment chatAttachment = new ChatAttachment();
        chatAttachment.setId(chatAttachmentId);
        chatAttachment.setFileData("attached text".getBytes());
        chatAttachment.setContentType(MediaType.TEXT_PLAIN_VALUE);

        when(ingestedDocumentService.get(ingestedDocumentId)).thenReturn(ingestedDocument);
        when(chatAttachmentRepository.findById(chatAttachmentId)).thenReturn(Optional.of(chatAttachment));
        when(etlService.prepare(anyList(), eq(ingestedDocument))).thenReturn(List.of(new Document("chunk")));
        grantedTo(ingestedDocumentId, DocumentPrincipal.chat(UUID.randomUUID()));

        documentService.resourceToVectorStore(ingestedDocumentId);

        // The bytes came off the attachment rather than the row, and were deliberately not copied
        // onto it: the attachment keeps the only copy until a promotion severs the two.
        verify(chatAttachmentRepository).findById(chatAttachmentId);
        verify(ingestedDocumentService, never()).storeContent(eq(ingestedDocumentId), any(byte[].class));
        verify(ingestedDocumentService).update(ingestedDocument, DocumentStatus.COMPLETED);
    }

    /**
     * A document uploaded straight to a conversation has no attachment and never will, so requiring
     * one would make the CHAT collection's own uploads unembeddable. What it does still require is
     * the chat id, which is what the CHAT retrieval tier filters on.
     */
    @Test
    void test_resourceToVectorStore_uuid_embeds_a_chat_document_that_came_from_no_attachment() {
        UUID ingestedDocumentId = UUID.randomUUID();
        UUID chatId = UUID.randomUUID();

        Map<String, Object> metadata = new HashMap<>();
        metadata.put(IngestedDocument.CHAT_ID, chatId.toString());

        IngestedDocument ingestedDocument = new IngestedDocument();
        ingestedDocument.setId(ingestedDocumentId);
        ingestedDocument.setDocumentSource(DocumentSource.USER);
        ingestedDocument.setContentType(MediaType.TEXT_PLAIN_VALUE);
        ingestedDocument.setFileName(CHAT_FILE_NAME);
        ingestedDocument.setMetadata(metadata);

        when(ingestedDocumentService.get(ingestedDocumentId)).thenReturn(ingestedDocument);
        storedContent(ingestedDocumentId);
        grantedTo(ingestedDocumentId, DocumentPrincipal.chat(chatId));

        Document chunk = new Document("chunk");
        when(etlService.prepare(anyList(), eq(ingestedDocument))).thenReturn(List.of(chunk));

        documentService.resourceToVectorStore(ingestedDocumentId);

        assertThat(chunk.getMetadata())
                .containsEntry(ENTITLEMENTS, List.of("chat:" + chatId))
                .containsEntry(CHAT_ID, chatId.toString())
                .containsEntry(FILE_NAME, CHAT_FILE_NAME)
                .doesNotContainKey(CHAT_ATTACHMENT_ID);

        verifyNoInteractions(chatAttachmentRepository);
        verify(ingestedDocumentService).update(ingestedDocument, DocumentStatus.COMPLETED);
    }

    /**
     * The queued path still runs the status-tracked overload of {@code EtlService.prepare} — the
     * same three processing calls as the untracked one, with {@code IngestedDocument} status
     * transitions interleaved.
     */
    @Test
    void test_resourceToVectorStore_uuid_runs_status_tracked_prepare_and_stamps_ingested_document_id() {
        UUID ingestedDocumentId = UUID.randomUUID();

        IngestedDocument ingestedDocument = new IngestedDocument();
        ingestedDocument.setId(ingestedDocumentId);
        ingestedDocument.setDocumentSource(DocumentSource.USER);
        ingestedDocument.setContentType(MediaType.TEXT_PLAIN_VALUE);
        ingestedDocument.setFileName("shared.txt");
        ingestedDocument.setCreated(ZonedDateTime.now());
        ingestedDocument.setUpdated(ZonedDateTime.now());

        when(ingestedDocumentService.get(ingestedDocumentId)).thenReturn(ingestedDocument);
        storedContent(ingestedDocumentId);
        grantedTo(ingestedDocumentId, DocumentPrincipal.global());

        Document chunk = new Document("chunk");
        when(etlService.prepare(anyList(), eq(ingestedDocument))).thenReturn(List.of(chunk));

        documentService.resourceToVectorStore(ingestedDocumentId);

        assertThat(chunk.getMetadata())
                .containsEntry(ENTITLEMENTS, List.of("global"))
                .containsEntry(DocumentService.INGESTED_DOCUMENT_ID, ingestedDocumentId)
                .doesNotContainKey(CHAT_ID);

        verify(etlService).prepare(anyList(), eq(ingestedDocument));
        verify(etlService, never()).prepare(anyList());
        verify(ingestedDocumentService).update(ingestedDocument, DocumentStatus.COMPLETED);
    }

    @Test
    void test_resourceToVectorStore_uuid_user_scope_also_stamps_user_id() {
        UUID ingestedDocumentId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();

        IngestedDocument ingestedDocument = new IngestedDocument();
        ingestedDocument.setId(ingestedDocumentId);
        ingestedDocument.setDocumentSource(DocumentSource.USER);
        ingestedDocument.setContentType(MediaType.TEXT_PLAIN_VALUE);
        ingestedDocument.setFileName("mine.txt");
        ingestedDocument.setCreated(ZonedDateTime.now());
        ingestedDocument.setUpdated(ZonedDateTime.now());

        when(ingestedDocumentService.get(ingestedDocumentId)).thenReturn(ingestedDocument);
        storedContent(ingestedDocumentId);
        grantedTo(ingestedDocumentId, DocumentPrincipal.user(ownerId));

        Document chunk = new Document("chunk");
        when(etlService.prepare(anyList(), eq(ingestedDocument))).thenReturn(List.of(chunk));

        documentService.resourceToVectorStore(ingestedDocumentId);

        assertThat(chunk.getMetadata())
                .containsEntry(ENTITLEMENTS, List.of("user:" + ownerId));
    }

    /**
     * A user's document is enriched and embedded on the key of the user who manages it, not the
     * shared service key.
     */
    @Test
    void test_resourceToVectorStore_uuid_ingests_a_users_document_on_its_owners_key() {
        UUID ingestedDocumentId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();

        IngestedDocument ingestedDocument = queuedUserDocument(ingestedDocumentId);

        when(ingestedDocumentService.get(ingestedDocumentId)).thenReturn(ingestedDocument);
        storedContent(ingestedDocumentId);
        grantedTo(ingestedDocumentId, DocumentPrincipal.user(ownerId));
        managedBy(ingestedDocumentId, DocumentPrincipal.user(ownerId));
        when(etlService.prepare(anyList(), eq(ingestedDocument))).thenReturn(List.of(new Document("chunk")));
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(1).run();
            return null;
        }).when(userLlmKeyService).runAsUser(eq(ownerId), any(Runnable.class));

        documentService.resourceToVectorStore(ingestedDocumentId);

        verify(userLlmKeyService).runAsUser(eq(ownerId), any(Runnable.class));
        verify(ingestedDocumentService).update(ingestedDocument, DocumentStatus.COMPLETED);
    }

    /**
     * An owner without a key gets no model call at all: the document fails before it is read, and the
     * queue marks it failed.
     */
    @Test
    void test_resourceToVectorStore_uuid_refuses_a_users_document_whose_owner_has_no_key() {
        UUID ingestedDocumentId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();

        managedBy(ingestedDocumentId, DocumentPrincipal.user(ownerId));
        doThrow(new LlmKeyMissingException()).when(userLlmKeyService).runAsUser(eq(ownerId), any(Runnable.class));

        assertThatThrownBy(() -> documentService.resourceToVectorStore(ingestedDocumentId))
                .isInstanceOf(LlmKeyMissingException.class);

        verifyNoInteractions(etlService, vectorStoreService);
    }

    /**
     * The shared corpus has no owner to charge, and is the one ingestion that runs on the service key.
     */
    @Test
    void test_resourceToVectorStore_uuid_ingests_a_global_document_without_a_users_key() {
        UUID ingestedDocumentId = UUID.randomUUID();

        IngestedDocument ingestedDocument = queuedUserDocument(ingestedDocumentId);

        when(ingestedDocumentService.get(ingestedDocumentId)).thenReturn(ingestedDocument);
        storedContent(ingestedDocumentId);
        grantedTo(ingestedDocumentId, DocumentPrincipal.global());
        managedBy(ingestedDocumentId, DocumentPrincipal.ragAdmin());
        when(etlService.prepare(anyList(), eq(ingestedDocument))).thenReturn(List.of(new Document("chunk")));

        documentService.resourceToVectorStore(ingestedDocumentId);

        verifyNoInteractions(userLlmKeyService);
        verify(ingestedDocumentService).update(ingestedDocument, DocumentStatus.COMPLETED);
    }

    /**
     * A PDF whose font has no height used to fail the whole document: Spring AI's layout reader
     * divided the gap between lines by the glyph height and rejected the infinite line count. PDFs
     * are read with Tika, which has no such computation, and which does not pad the text out to the
     * page's layout with runs of spaces.
     */
    @Test
    void test_read_pdf_reads_a_pdf_whose_font_has_no_height_without_padding() throws IOException {
        DocumentService unstubbed = new DocumentService(vectorStoreService, etlService, ingestedDocumentService,
                uriContentFetcher, chatAttachmentRepository, documentEntitlementService, userLlmKeyService);

        Resource pdf = new ByteArrayResource(zeroHeightFontPdf("First line", "Second line"));

        List<Document> documents = unstubbed.read(pdf, MediaType.APPLICATION_PDF_VALUE);

        assertThat(documents)
                .extracting(Document::getText)
                .anySatisfy(text -> assertThat(text)
                        .contains("First line")
                        .contains("Second line")
                        .doesNotContainPattern(" {10,}"));
    }

    /**
     * Two lines of text, 40pt apart, in a Type3 font whose {@code FontBBox} is all zeros, which is
     * what PDFBox reports as every glyph's height.
     */
    private static byte[] zeroHeightFontPdf(String firstLine, String secondLine) throws IOException {
        try (PDDocument pdDocument = new PDDocument()) {
            PDPage pdPage = new PDPage();
            pdDocument.addPage(pdPage);

            COSDictionary font = new COSDictionary();
            font.setItem(COSName.TYPE, COSName.FONT);
            font.setItem(COSName.SUBTYPE, COSName.TYPE3);
            font.setItem(COSName.FONT_BBOX, new COSArray(List.of(
                    COSInteger.ZERO, COSInteger.ZERO, COSInteger.ZERO, COSInteger.ZERO)));
            font.setItem(COSName.FONT_MATRIX, new COSArray(List.of(
                    new COSFloat(0.001f), COSInteger.ZERO, COSInteger.ZERO,
                    new COSFloat(0.001f), COSInteger.ZERO, COSInteger.ZERO)));

            COSDictionary charProcs = new COSDictionary();
            COSArray differences = new COSArray();
            differences.add(COSInteger.get(' '));
            COSArray widths = new COSArray();

            for (char character = ' '; character <= '~'; character++) {
                String glyphName = "g" + (int) character;
                differences.add(COSName.getPDFName(glyphName));
                charProcs.setItem(glyphName, stream(pdDocument, "500 0 d0"));
                widths.add(COSInteger.get(500));
            }

            COSDictionary encoding = new COSDictionary();
            encoding.setItem(COSName.TYPE, COSName.ENCODING);
            encoding.setItem(COSName.DIFFERENCES, differences);

            font.setItem(COSName.CHAR_PROCS, charProcs);
            font.setItem(COSName.ENCODING, encoding);
            font.setInt(COSName.FIRST_CHAR, ' ');
            font.setInt(COSName.LAST_CHAR, '~');
            font.setItem(COSName.WIDTHS, widths);
            font.setItem(COSName.TO_UNICODE, stream(pdDocument,
                    "/CIDInit /ProcSet findresource begin 12 dict begin begincmap /CMapName /Identity def "
                            + "1 begincodespacerange <20> <7E> endcodespacerange "
                            + "1 beginbfrange <20> <7E> <0020> endbfrange "
                            + "endcmap CMapName currentdict /CMap defineresource pop end end"));

            COSDictionary fonts = new COSDictionary();
            fonts.setItem(COSName.getPDFName("F1"), font);
            PDResources pdResources = new PDResources();
            pdResources.getCOSObject().setItem(COSName.FONT, fonts);
            pdPage.setResources(pdResources);

            pdPage.getCOSObject().setItem(COSName.CONTENTS, stream(pdDocument,
                    "BT /F1 12 Tf 72 700 Td (" + firstLine + ") Tj 0 -40 Td (" + secondLine + ") Tj ET"));

            ByteArrayOutputStream pdfBytes = new ByteArrayOutputStream();
            pdDocument.save(pdfBytes);

            return pdfBytes.toByteArray();
        }
    }

    private static COSStream stream(PDDocument pdDocument, String content) throws IOException {
        COSStream cosStream = pdDocument.getDocument().createCOSStream();

        try (OutputStream outputStream = cosStream.createOutputStream()) {
            outputStream.write(content.getBytes(StandardCharsets.US_ASCII));
        }

        return cosStream;
    }

    private void managedBy(UUID ingestedDocumentId, DocumentPrincipal principal) {
        when(documentEntitlementService.principals(ingestedDocumentId, GrantKind.MANAGE))
                .thenReturn(List.of(principal));
    }

    private static IngestedDocument queuedUserDocument(UUID ingestedDocumentId) {
        IngestedDocument ingestedDocument = new IngestedDocument();
        ingestedDocument.setId(ingestedDocumentId);
        ingestedDocument.setDocumentSource(DocumentSource.USER);
        ingestedDocument.setContentType(MediaType.TEXT_PLAIN_VALUE);
        ingestedDocument.setFileName("mine.txt");
        ingestedDocument.setCreated(ZonedDateTime.now());
        ingestedDocument.setUpdated(ZonedDateTime.now());

        return ingestedDocument;
    }
}
