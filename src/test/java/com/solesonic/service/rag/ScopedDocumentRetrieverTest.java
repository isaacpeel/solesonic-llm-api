package com.solesonic.service.rag;

import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.rag.DocumentPrincipal;
import com.solesonic.service.llm.LlmCredentialScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ScopedDocumentRetrieverTest {

    private static final int TOP_K = 5;

    private static final LlmApiKey LLM_API_KEY = new LlmApiKey("sk-user-0000000001");

    @Mock
    private VectorStore vectorStore;

    private final FilterExpressionBuilder filterExpressionBuilder = new FilterExpressionBuilder();

    private final Query query = new Query("what does the contract say?");

    private static final double CHAT_THRESHOLD = 0.5;
    private static final double USER_THRESHOLD = 0.65;
    private static final double GLOBAL_THRESHOLD = 0.75;

    private static final DocumentPrincipal CHAT_PRINCIPAL = DocumentPrincipal.chat(UUID.randomUUID());
    private static final DocumentPrincipal USER_PRINCIPAL = DocumentPrincipal.user(UUID.randomUUID());
    private static final DocumentPrincipal GLOBAL_PRINCIPAL = DocumentPrincipal.global();

    private List<ScopedDocumentRetriever.ScopedTier> tiers() {
        return List.of(
                tier(CHAT_PRINCIPAL, CHAT_THRESHOLD),
                tier(USER_PRINCIPAL, USER_THRESHOLD),
                tier(GLOBAL_PRINCIPAL, GLOBAL_THRESHOLD));
    }

    private ScopedDocumentRetriever.ScopedTier tier(DocumentPrincipal principal, double similarityThreshold) {
        return new ScopedDocumentRetriever.ScopedTier(principal,
                filterExpressionBuilder.eq("entitlements", principal.key()).build(),
                similarityThreshold);
    }

    private ScopedDocumentRetriever retriever() {
        return new ScopedDocumentRetriever(vectorStore, TOP_K, tiers(), LLM_API_KEY);
    }

    private List<SearchRequest> capturedSearches() {
        ArgumentCaptor<SearchRequest> searchCaptor = ArgumentCaptor.forClass(SearchRequest.class);

        verify(vectorStore, org.mockito.Mockito.atLeastOnce()).similaritySearch(searchCaptor.capture());

        return searchCaptor.getAllValues();
    }

    private static String entitlementOf(SearchRequest searchRequest) {
        Filter.Expression filterExpression = searchRequest.getFilterExpression();

        assertThat(filterExpression).isNotNull();

        Filter.Operand right = Objects.requireNonNull(filterExpression.right());

        assertThat(right).isInstanceOf(Filter.Value.class);

        return String.valueOf(((Filter.Value) right).value());
    }

    private ScopedDocumentRetriever retrieverWithChatFloor(int floorTopK, int topK) {
        ScopedDocumentRetriever.ScopedTier chatTier = new ScopedDocumentRetriever.ScopedTier(CHAT_PRINCIPAL,
                filterExpressionBuilder.eq("entitlements", CHAT_PRINCIPAL.key()).build(),
                CHAT_THRESHOLD, floorTopK);

        return new ScopedDocumentRetriever(vectorStore, topK,
                List.of(chatTier, tier(USER_PRINCIPAL, USER_THRESHOLD), tier(GLOBAL_PRINCIPAL, GLOBAL_THRESHOLD)),
                LLM_API_KEY);
    }

    private static Document chunk(String id) {
        return Document.builder().id(id).text("chunk " + id).build();
    }

    /**
     * A vague follow-up ("summarize this") rarely clears the threshold against the document it is
     * about. When the chat tier finds nothing, the floor searches it once more with no threshold —
     * still filtered to this chat — so the model at least sees the conversation's own document.
     */
    @Test
    void chatFloorSearchesAgainWithoutAThresholdWhenTheChatTierIsEmpty() {
        when(vectorStore.similaritySearch(any(SearchRequest.class)))
                .thenReturn(List.of())                                       // chat, normal
                .thenReturn(List.of(chunk("c1"), chunk("c2"), chunk("c3")))  // chat, floor
                .thenReturn(List.of())                                       // user
                .thenReturn(List.of());                                      // global

        List<Document> retrieved = retrieverWithChatFloor(3, TOP_K).retrieve(query);

        assertThat(retrieved).extracting(Document::getId).containsExactly("c1", "c2", "c3");

        List<SearchRequest> searches = capturedSearches();

        assertThat(searches).hasSize(4);
        assertThat(entitlementOf(searches.get(1))).isEqualTo(CHAT_PRINCIPAL.key());
        assertThat(searches.get(1).getSimilarityThreshold()).isZero();
        assertThat(searches.get(1).getTopK()).isEqualTo(3);
        assertThat(searches.get(2).getTopK()).isEqualTo(TOP_K - 3);
    }

    @Test
    void chatFloorDoesNotFireWhenTheChatTierFoundSomething() {
        when(vectorStore.similaritySearch(any(SearchRequest.class)))
                .thenReturn(List.of(chunk("c1")))
                .thenReturn(List.of());

        retrieverWithChatFloor(3, TOP_K).retrieve(query);

        assertThat(capturedSearches()).hasSize(3);
    }

    @Test
    void chatFloorIsOffAtZero() {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());

        retrieverWithChatFloor(0, TOP_K).retrieve(query);

        assertThat(capturedSearches()).hasSize(3);
    }

    /**
     * The floor spends from the same budget as everything else and never exceeds what remains.
     */
    @Test
    void chatFloorNeverExceedsTheBudget() {
        when(vectorStore.similaritySearch(any(SearchRequest.class)))
                .thenReturn(List.of())
                .thenReturn(List.of(chunk("c1"), chunk("c2")));

        List<Document> retrieved = retrieverWithChatFloor(10, 2).retrieve(query);

        assertThat(retrieved).hasSize(2);
        assertThat(capturedSearches().get(1).getTopK()).isEqualTo(2);
    }

    /**
     * The floor relaxes the threshold, never the filter: it can only surface this chat's own chunks.
     */
    @Test
    void chatFloorKeepsTheChatFilter() {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());

        retrieverWithChatFloor(3, TOP_K).retrieve(query);

        List<SearchRequest> searches = capturedSearches();

        assertThat(entitlementOf(searches.get(0))).isEqualTo(CHAT_PRINCIPAL.key());
        assertThat(entitlementOf(searches.get(1))).isEqualTo(CHAT_PRINCIPAL.key());
    }

    /**
     * The order the tiers are searched in is the order their results are handed downstream, which is
     * half of what precedence means here.
     */
    @Test
    void searchesConversationThenUserThenGlobal() {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());

        retriever().retrieve(query);

        assertThat(capturedSearches())
                .extracting(ScopedDocumentRetrieverTest::entitlementOf)
                .containsExactly(CHAT_PRINCIPAL.key(), USER_PRINCIPAL.key(), GLOBAL_PRINCIPAL.key());
    }

    /**
     * The other half: a conversation's own documents are preferentially <em>included</em>, not just
     * ordered first. A tier that fills the budget leaves nothing for the broader ones, so a chat
     * document cannot be crowded out by a global corpus that happens to phrase things closer to the
     * question.
     */
    @Test
    void stopsSearchingOnceTheBudgetIsSpent() {
        List<Document> full = List.of(
                new Document("one"), new Document("two"), new Document("three"),
                new Document("four"), new Document("five"));

        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(full);

        List<Document> retrieved = retriever().retrieve(query);

        assertThat(retrieved).hasSize(TOP_K);

        //Only the conversation tier ran; the budget was gone before the other two.
        assertThat(capturedSearches())
                .extracting(ScopedDocumentRetrieverTest::entitlementOf)
                .containsExactly(CHAT_PRINCIPAL.key());
    }

    /**
     * A partly-filled tier hands the remainder on rather than letting the next tier search for the
     * whole budget again, which would return more documents than were asked for.
     */
    @Test
    void passesTheRemainingBudgetToTheNextTier() {
        when(vectorStore.similaritySearch(any(SearchRequest.class)))
                .thenReturn(List.of(new Document("chat one"), new Document("chat two")))
                .thenReturn(List.of(new Document("user one")))
                .thenReturn(List.of(new Document("global one")));

        List<Document> retrieved = retriever().retrieve(query);

        assertThat(retrieved).hasSize(4);

        assertThat(capturedSearches())
                .extracting(SearchRequest::getTopK)
                .containsExactly(TOP_K, TOP_K - 2, TOP_K - 3);
    }

    /**
     * Each tier applies its own threshold rather than one shared across all three — a CHAT-scope
     * chunk is already narrowed to this exact conversation, so it can tolerate a looser bar than
     * USER or GLOBAL, where the threshold is doing real precision work over a much larger pool.
     */
    @Test
    void appliesEachTiersOwnSimilarityThreshold() {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());

        retriever().retrieve(query);

        assertThat(capturedSearches())
                .extracting(SearchRequest::getSimilarityThreshold)
                .containsExactly(CHAT_THRESHOLD, USER_THRESHOLD, GLOBAL_THRESHOLD);
    }

    /**
     * A chunk granted to both a conversation and a user matches two tiers, and must still be
     * returned once.
     * <p>
     * This could not happen under the old model — a chunk carried exactly one {@code scope}, so the
     * tiers were mutually exclusive by construction and the retriever needed no de-duplication. An
     * {@code entitlements} array can name several principals, so the guarantee is gone and has to be
     * enforced here instead. Without it the duplicate would consume two of the {@code topK} budget
     * and reach the model as the same passage twice.
     */
    @Test
    void returnsAChunkOnceEvenWhenItMatchesTwoTiers() {
        Document shared = new Document("granted to the chat and to the user");

        when(vectorStore.similaritySearch(any(SearchRequest.class)))
                .thenReturn(List.of(shared))
                .thenReturn(List.of(shared))
                .thenReturn(List.of(new Document("global one")));

        List<Document> retrieved = retriever().retrieve(query);

        assertThat(retrieved).extracting(Document::getId).doesNotHaveDuplicates();
        assertThat(retrieved).hasSize(2);
    }

    @Test
    void searchesNothingWithoutTiers() {
        ScopedDocumentRetriever retriever = new ScopedDocumentRetriever(vectorStore, TOP_K, List.of(), LLM_API_KEY);

        assertThat(retriever.retrieve(query)).isEmpty();

        verify(vectorStore, never()).similaritySearch(any(SearchRequest.class));
    }

    /**
     * The query is embedded inside the search, on whatever thread the advisor runs it on, so the
     * user's key has to be bound by the retriever itself.
     */
    @Test
    void searchesEveryTierOnTheUsersKey() {
        List<Optional<LlmApiKey>> keysSeen = new ArrayList<>();

        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenAnswer(_ -> {
            keysSeen.add(LlmCredentialScope.userKey());
            return List.of();
        });

        retriever().retrieve(query);

        assertThat(keysSeen).hasSize(3).containsOnly(Optional.of(LLM_API_KEY));
    }

    private ScopedDocumentRetriever retrieverWithWholeChatTier(java.util.function.Supplier<List<Document>> wholeTier) {
        ScopedDocumentRetriever.ScopedTier chatTier = new ScopedDocumentRetriever.ScopedTier(CHAT_PRINCIPAL,
                filterExpressionBuilder.eq("entitlements", CHAT_PRINCIPAL.key()).build(),
                CHAT_THRESHOLD, 0, wholeTier);

        return new ScopedDocumentRetriever(vectorStore, TOP_K,
                List.of(chatTier, tier(USER_PRINCIPAL, USER_THRESHOLD), tier(GLOBAL_PRINCIPAL, GLOBAL_THRESHOLD)),
                LLM_API_KEY);
    }

    /**
     * A conversation small enough to include in full is not searched at all, comes first, and does not
     * eat the budget of the tiers after it, even when it has more chunks than {@code topK}.
     */
    @Test
    void wholeChatTierReplacesTheChatSearchAndLeavesTheBudgetToTheOthers() {
        List<Document> wholeChat = List.of(chunk("w0"), chunk("w1"), chunk("w2"), chunk("w3"), chunk("w4"), chunk("w5"));

        when(vectorStore.similaritySearch(any(SearchRequest.class)))
                .thenReturn(List.of(chunk("u1")))   // user
                .thenReturn(List.of(chunk("g1")));  // global

        List<Document> retrieved = retrieverWithWholeChatTier(() -> wholeChat).retrieve(query);

        assertThat(retrieved).extracting(Document::getId)
                .containsExactly("w0", "w1", "w2", "w3", "w4", "w5", "u1", "g1");

        List<SearchRequest> searches = capturedSearches();

        assertThat(searches).hasSize(2);
        assertThat(entitlementOf(searches.get(0))).isEqualTo(USER_PRINCIPAL.key());
        assertThat(searches.get(0).getTopK()).isEqualTo(TOP_K);
        assertThat(entitlementOf(searches.get(1))).isEqualTo(GLOBAL_PRINCIPAL.key());
        assertThat(searches.get(1).getTopK()).isEqualTo(TOP_K - 1);
    }

    /**
     * Too large, or a failed lookup, comes back empty, and the chat tier is searched as before.
     */
    @Test
    void anEmptyWholeChatTierFallsBackToTheSearch() {
        when(vectorStore.similaritySearch(any(SearchRequest.class)))
                .thenReturn(List.of(chunk("c1")))
                .thenReturn(List.of())
                .thenReturn(List.of());

        List<Document> retrieved = retrieverWithWholeChatTier(List::of).retrieve(query);

        assertThat(retrieved).extracting(Document::getId).containsExactly("c1");

        List<SearchRequest> searches = capturedSearches();

        assertThat(searches).hasSize(3);
        assertThat(entitlementOf(searches.get(0))).isEqualTo(CHAT_PRINCIPAL.key());
        assertThat(searches.get(0).getSimilarityThreshold()).isEqualTo(CHAT_THRESHOLD);
    }
}
