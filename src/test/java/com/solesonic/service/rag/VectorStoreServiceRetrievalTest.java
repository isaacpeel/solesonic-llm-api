package com.solesonic.service.rag;

import com.solesonic.model.ingestion.DocumentStatus;
import com.solesonic.model.ingestion.IngestedDocument;
import com.solesonic.model.ingestion.VectorDocument;
import com.solesonic.model.rag.DocumentPrincipal;
import com.solesonic.model.rag.RetrievalMetadata;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.user.UserPreferences;
import com.solesonic.repository.ingestion.IngestedDocumentRepository;
import com.solesonic.repository.rag.VectorStoreRepository;
import com.solesonic.service.user.UserPreferencesService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.solesonic.model.rag.RetrievalMetadata.ENTITLEMENTS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The real advisor {@link VectorStoreService} builds, run through a {@link ChatClient} against stub
 * models, so the gating is proven end to end: a chat with no documents of its own retrieves, and
 * costs, exactly what it did before; one with documents gets the floor, compression and manifest
 * only as configured.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class VectorStoreServiceRetrievalTest {

    private static final LlmApiKey LLM_API_KEY = new LlmApiKey("sk-user-0000000001");

    @Mock
    private VectorStore vectorStore;

    @Mock
    private VectorStoreRepository vectorStoreRepository;

    @Mock
    private UserPreferencesService userPreferencesService;

    @Mock
    private OpenAiChatModel taskChatModel;

    @Mock
    private IngestedDocumentRepository ingestedDocumentRepository;

    private VectorStoreService vectorStoreService;

    private final List<Prompt> seenByChatModel = new ArrayList<>();

    private UUID userId;
    private UUID chatId;

    @BeforeEach
    void beforeEach() {
        userId = UUID.randomUUID();
        chatId = UUID.randomUUID();

        vectorStoreService = new VectorStoreService(vectorStore, vectorStoreRepository, userPreferencesService,
                taskChatModel, ingestedDocumentRepository);

        ReflectionTestUtils.setField(vectorStoreService, "defaultChatSimilarityThreshold", 0.5);
        ReflectionTestUtils.setField(vectorStoreService, "defaultUserSimilarityThreshold", 0.65);
        ReflectionTestUtils.setField(vectorStoreService, "defaultGlobalSimilarityThreshold", 0.75);
        ReflectionTestUtils.setField(vectorStoreService, "maxQueryChars", 200);

        when(userPreferencesService.get(userId)).thenReturn(new UserPreferences());
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());
        when(taskChatModel.getDefaultOptions()).thenReturn(OpenAiChatOptions.builder().build());
        when(taskChatModel.getOptions()).thenReturn(OpenAiChatOptions.builder().build());
        when(taskChatModel.call(any(Prompt.class))).thenReturn(
                new ChatResponse(List.of(new Generation(new AssistantMessage("Does the warranty cover labor?")))));
    }

    private void configure(boolean compression, int floor) {
        ReflectionTestUtils.setField(vectorStoreService, "queryCompressionEnabled", compression);
        ReflectionTestUtils.setField(vectorStoreService, "chatFloorTopK", floor);
    }

    private void chatHasDocuments(String... fileNames) {
        List<IngestedDocument> documents = new ArrayList<>();

        for (String fileName : fileNames) {
            IngestedDocument ingestedDocument = new IngestedDocument();
            ingestedDocument.setId(UUID.randomUUID());
            ingestedDocument.setFileName(fileName);
            documents.add(ingestedDocument);
        }

        when(ingestedDocumentRepository.findAllChatDocumentsManagedBy(eq(userId.toString()), eq(chatId.toString()),
                eq(DocumentStatus.COMPLETED), any(Pageable.class))).thenReturn(new PageImpl<>(documents));
    }

    /**
     * Sends {@code message} after one earlier exchange, through the advisor under test.
     */
    private String askFollowUp(String message) {
        ChatModel chatModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                seenByChatModel.add(prompt);
                return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
            }
        };

        Advisor advisor = vectorStoreService.retrievalAugmentationAdvisor(userId, chatId, LLM_API_KEY);

        return ChatClient.builder(chatModel).build().prompt()
                .messages(new UserMessage("Summarize the attached warranty."),
                        new AssistantMessage("It covers parts for two years."))
                .user(message)
                .advisors(advisor)
                .call()
                .content();
    }

    private List<SearchRequest> searches() {
        ArgumentCaptor<SearchRequest> captor = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectorStore, atLeastOnce()).similaritySearch(captor.capture());
        return captor.getAllValues();
    }

    private String lastUserTextSeenByModel() {
        return seenByChatModel.getLast().getUserMessage().getText();
    }

    private void sharedChatHasDocuments(String... fileNames) {
        List<IngestedDocument> documents = new ArrayList<>();

        for (String fileName : fileNames) {
            IngestedDocument ingestedDocument = new IngestedDocument();
            ingestedDocument.setId(UUID.randomUUID());
            ingestedDocument.setFileName(fileName);
            documents.add(ingestedDocument);
        }

        when(ingestedDocumentRepository.findAllChatDocuments(eq(chatId.toString()), eq(DocumentStatus.COMPLETED),
                any(Pageable.class))).thenReturn(new PageImpl<>(documents));
    }

    private String askShared(String message) {
        ChatModel chatModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                seenByChatModel.add(prompt);
                return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
            }
        };

        Advisor advisor = vectorStoreService.sharedRetrievalAugmentationAdvisor(chatId, LLM_API_KEY);

        return ChatClient.builder(chatModel).build().prompt()
                .user(message)
                .advisors(advisor)
                .call()
                .content();
    }

    /**
     * A shared conversation is read by people other than the sender, so it reaches into none of their
     * personal documents: the conversation's own, which every participant added to, then the global corpus.
     */
    @Test
    void theSharedAdvisorSearchesExactlyTheChatAndGlobalTiers() {
        configure(false, 0);
        sharedChatHasDocuments();

        askShared("What is our holiday policy?");

        List<SearchRequest> searches = searches();

        assertThat(searches).hasSize(2);
        assertThat(searches.get(0).getFilterExpression().toString())
                .contains(ENTITLEMENTS)
                .contains("chat")
                .contains(chatId.toString())
                .doesNotContain(userId.toString());
        assertThat(searches.get(0).getSimilarityThreshold()).isEqualTo(0.5);
        assertThat(searches.get(1).getFilterExpression().toString())
                .contains(ENTITLEMENTS)
                .contains("global")
                .doesNotContain(chatId.toString())
                .doesNotContain(userId.toString());
        assertThat(searches.get(1).getSimilarityThreshold()).isEqualTo(0.75);
        verify(userPreferencesService, never()).get(any());
        verify(ingestedDocumentRepository, never()).findAllChatDocumentsManagedBy(any(), any(), any(), any());
    }

    @Test
    void theSharedManifestListsEveryParticipantsDocuments() {
        configure(false, 0);
        sharedChatHasDocuments("alice-notes.pdf", "bob-warranty.pdf");

        askShared("Does it cover labor?");

        assertThat(lastUserTextSeenByModel())
                .endsWith("Does it cover labor?\n")
                .contains("\"alice-notes.pdf\"")
                .contains("\"bob-warranty.pdf\"")
                .contains("Their text is NOT included with this message");
    }

    @Test
    void aSharedChatWithoutDocumentsHasNoManifestAndNoFloor() {
        configure(true, 3);
        sharedChatHasDocuments();

        askShared("What is our holiday policy?");

        assertThat(searches()).hasSize(2);
        assertThat(lastUserTextSeenByModel()).isEqualTo("What is our holiday policy?");
        verify(taskChatModel, never()).call(any(Prompt.class));
    }

    @Test
    void aSharedChatWithDocumentsGetsTheFloorOnItsChatTierWhenConfigured() {
        configure(false, 3);
        sharedChatHasDocuments("warranty.pdf");

        askShared("Summarize this");

        List<SearchRequest> searches = searches();

        assertThat(searches).hasSize(3);
        assertThat(searches.get(1).getSimilarityThreshold()).isZero();
        assertThat(searches.get(1).getTopK()).isEqualTo(3);
        assertThat(searches.get(1).getFilterExpression().toString()).contains(chatId.toString());
    }

    @Test
    void aFailedSharedManifestLookupCostsTheTurnNothing() {
        configure(false, 0);
        when(ingestedDocumentRepository.findAllChatDocuments(any(), any(), any(Pageable.class)))
                .thenThrow(new IllegalStateException("db down"));

        askShared("hello");

        assertThat(searches()).hasSize(2);
        assertThat(lastUserTextSeenByModel()).isEqualTo("hello");
    }

    @Test
    void aChatWithoutDocumentsBehavesAsBeforeEvenWithEverythingEnabled() {
        configure(true, 3);
        chatHasDocuments();

        askFollowUp("Does it cover labor?");

        verify(taskChatModel, never()).call(any(Prompt.class));
        assertThat(searches()).hasSize(3);
        assertThat(searches()).allSatisfy(search -> assertThat(search.getQuery()).isEqualTo("Does it cover labor?"));
        assertThat(lastUserTextSeenByModel()).isEqualTo("Does it cover labor?");
    }

    @Test
    void aChatWithDocumentsAndEverythingOffOnlyGainsTheManifest() {
        configure(false, 0);
        chatHasDocuments("warranty.pdf");

        askFollowUp("Does it cover labor?");

        verify(taskChatModel, never()).call(any(Prompt.class));
        assertThat(searches()).hasSize(3);
        assertThat(lastUserTextSeenByModel())
                .endsWith("Does it cover labor?\n")
                .contains("\"warranty.pdf\"")
                .contains("Their text is NOT included with this message");
    }

    @Test
    void aChatWithDocumentsGetsTheFloorWhenConfigured() {
        configure(false, 3);
        chatHasDocuments("warranty.pdf");

        askFollowUp("Summarize this");

        List<SearchRequest> searches = searches();

        assertThat(searches).hasSize(4);
        assertThat(searches.get(1).getSimilarityThreshold()).isZero();
        assertThat(searches.get(1).getTopK()).isEqualTo(3);
    }

    @Test
    void aFollowUpInAChatWithDocumentsIsCompressedBeforeItIsEmbedded() {
        configure(true, 0);
        chatHasDocuments("warranty.pdf");

        askFollowUp("Does it cover labor?");

        verify(taskChatModel).call(any(Prompt.class));
        assertThat(searches()).allSatisfy(search ->
                assertThat(search.getQuery()).isEqualTo("Does the warranty cover labor?"));

        // The model still answers the question as the user asked it.
        assertThat(lastUserTextSeenByModel()).endsWith("Does it cover labor?\n");
    }

    @Test
    void aFailingTaskModelFallsBackToTheRawQuery() {
        configure(true, 0);
        chatHasDocuments("warranty.pdf");
        when(taskChatModel.call(any(Prompt.class))).thenThrow(new IllegalStateException("task model down"));

        String answer = askFollowUp("Does it cover labor?");

        assertThat(answer).isEqualTo("ok");
        assertThat(searches()).allSatisfy(search -> assertThat(search.getQuery()).isEqualTo("Does it cover labor?"));
    }

    /**
     * Listing the chat's documents is one more query on the turn's path; if it fails, the turn
     * retrieves exactly as it did before rather than failing.
     */
    @Test
    void aFailingDocumentLookupDegradesToNoDocuments() {
        configure(true, 3);
        when(ingestedDocumentRepository.findAllChatDocumentsManagedBy(any(), any(), any(), any()))
                .thenThrow(new IllegalStateException("db down"));

        String answer = askFollowUp("Does it cover labor?");

        assertThat(answer).isEqualTo("ok");
        verify(taskChatModel, never()).call(any(Prompt.class));
        assertThat(searches()).hasSize(3);
    }

    @Test
    void theEmbeddedQueryIsTruncatedToTheLimit() {
        configure(false, 0);
        chatHasDocuments();

        askFollowUp("x".repeat(500));

        assertThat(searches()).allSatisfy(search -> assertThat(search.getQuery()).hasSize(200));
    }

    /**
     * A conversation-less call has no chat tier and no documents to look up.
     */
    @Test
    void aCallWithoutAChatNeverLooksUpDocuments() {
        configure(true, 3);

        Advisor advisor = vectorStoreService.retrievalAugmentationAdvisor(userId, null, LLM_API_KEY);

        assertThat(advisor).isNotNull();
        verify(ingestedDocumentRepository, never()).findAllChatDocumentsManagedBy(any(), any(), any(), any());
    }

    private void chatChunksTotal(long totalChars, String fileName, String... texts) {
        String chatKey = DocumentPrincipal.chat(chatId).key();
        List<VectorDocument> chunks = new ArrayList<>();

        for (int index = 0; index < texts.length; index++) {
            VectorDocument vectorDocument = new VectorDocument();
            vectorDocument.setId(UUID.randomUUID());
            vectorDocument.setContent(texts[index]);
            vectorDocument.setMetadata(new java.util.HashMap<>(java.util.Map.of(
                    RetrievalMetadata.FILE_NAME, fileName,
                    "chunk_index", index,
                    ENTITLEMENTS, List.of(chatKey))));
            chunks.add(vectorDocument);
        }

        when(vectorStoreRepository.totalContentLength(chatKey)).thenReturn(totalChars);
        when(vectorStoreRepository.findAllByEntitlementInReadingOrder(chatKey)).thenReturn(chunks);
    }

    private List<SearchRequest> searchesIfAny() {
        ArgumentCaptor<SearchRequest> captor = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectorStore, org.mockito.Mockito.atLeast(0)).similaritySearch(captor.capture());
        return captor.getAllValues();
    }

    /**
     * The chat from the bug report: "Explain this guide" resembles nothing in the guide, so a search
     * found no passage and the model guessed. A chat whose documents fit under the cap is not searched;
     * the model gets every chunk, in order, under the file's name.
     */
    @Test
    void aSmallChatDocumentReachesTheModelInFullWithoutAChatSearch() {
        configure(false, 0);
        ReflectionTestUtils.setField(vectorStoreService, "chatWholeDocumentMaxChars", 60_000L);
        chatHasDocuments("REPLICATION-GUIDE.md");
        String[] sections = java.util.stream.IntStream.range(0, 8)
                .mapToObj(index -> "Section " + index + " of the guide.")
                .toArray(String[]::new);
        chatChunksTotal(200, "REPLICATION-GUIDE.md", sections);

        askFollowUp("Explain this guide");

        String seen = lastUserTextSeenByModel();

        assertThat(seen)
                .contains("full text of the documents attached to this conversation")
                .contains("--- Document: \"REPLICATION-GUIDE.md\" ---")
                .doesNotContain("NOT included");

        // In reading order, although Spring AI's joiner re-sorts the chunks through a hash map.
        for (int index = 0; index < sections.length; index++) {
            assertThat(seen).contains(sections[index]);

            if (index > 0) {
                assertThat(seen.indexOf(sections[index - 1])).isLessThan(seen.indexOf(sections[index]));
            }
        }

        assertThat(searchesIfAny())
                .extracting(searchRequest -> searchRequest.getFilterExpression().toString())
                .noneMatch(filter -> filter.contains(DocumentPrincipal.chat(chatId).key()));
    }

    /**
     * Over the cap, the documents are searched exactly as before and nothing is loaded in full.
     */
    @Test
    void aLargeChatDocumentIsSearchedAsBefore() {
        configure(false, 0);
        ReflectionTestUtils.setField(vectorStoreService, "chatWholeDocumentMaxChars", 100L);
        chatHasDocuments("big.csv");
        when(vectorStoreRepository.totalContentLength(DocumentPrincipal.chat(chatId).key())).thenReturn(5_000_000L);

        askFollowUp("Explain this file");

        assertThat(searches())
                .extracting(searchRequest -> searchRequest.getFilterExpression().toString())
                .anyMatch(filter -> filter.contains(DocumentPrincipal.chat(chatId).key()));
        verify(vectorStoreRepository, never()).findAllByEntitlementInReadingOrder(any());
        assertThat(lastUserTextSeenByModel()).contains("Their text is NOT included with this message");
    }

    /**
     * A shared conversation gets the same treatment for its own documents.
     */
    @Test
    void aSharedChatsSmallDocumentAlsoReachesTheModelInFull() {
        configure(false, 0);
        ReflectionTestUtils.setField(vectorStoreService, "chatWholeDocumentMaxChars", 60_000L);
        sharedChatHasDocuments("agenda.md");
        chatChunksTotal(20, "agenda.md", "Item one: budget.");

        askShared("What's on the agenda?");

        assertThat(lastUserTextSeenByModel())
                .contains("--- Document: \"agenda.md\" ---")
                .contains("Item one: budget.");
    }

    /**
     * A chat with no documents of its own never asks for them in full.
     */
    @Test
    void aChatWithoutDocumentsNeverLoadsThemInFull() {
        configure(false, 0);
        ReflectionTestUtils.setField(vectorStoreService, "chatWholeDocumentMaxChars", 60_000L);
        chatHasDocuments();

        askFollowUp("Hello");

        verify(vectorStoreRepository, never()).totalContentLength(any());
    }
}
