package com.solesonic.service.rag;

import com.solesonic.model.VectorSearch;
import com.solesonic.model.rag.DocumentPrincipal;
import com.solesonic.model.rag.RetrievalMetadata;
import com.solesonic.model.ingestion.VectorDocument;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.user.UserPreferences;
import com.solesonic.model.ingestion.DocumentStatus;
import com.solesonic.model.ingestion.IngestedDocument;
import com.solesonic.repository.ingestion.IngestedDocumentRepository;
import com.solesonic.repository.rag.VectorStoreRepository;
import com.solesonic.service.llm.LlmCredentialScope;
import com.solesonic.service.user.UserPreferencesService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.document.Document;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.preretrieval.query.expansion.MultiQueryExpander;
import org.springframework.ai.rag.preretrieval.query.transformation.CompressionQueryTransformer;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static com.solesonic.config.openai.RagTaskOpenAiConfig.RAG_TASK_CHAT_MODEL;
import static com.solesonic.model.rag.RetrievalMetadata.ENTITLEMENTS;

@Service
public class VectorStoreService {
    private static final Logger log = LoggerFactory.getLogger(VectorStoreService.class);

    private static final int RETRIEVAL_TOP_K = 15;
    private static final int RERANK_TOP_N = 5;
    private static final int EXPANSION_QUERIES = 3;

    /**
     * How many of a conversation's documents are named to the model. A guard on prompt size; a chat
     * with more than this many documents is rare, and naming most of them is what matters.
     */
    private static final int MANIFEST_DOCUMENTS = 20;

    private final VectorStore vectorStore;
    private final VectorStoreRepository vectorStoreRepository;
    private final UserPreferencesService userPreferencesService;
    private final OpenAiChatModel taskChatModel;

    /**
     * The repository, not {@code IngestedDocumentService}: that service depends on this one.
     */
    private final IngestedDocumentRepository ingestedDocumentRepository;

    @Value("${solesonic.llm.retrieval.similarity-threshold.chat}")
    private Double defaultChatSimilarityThreshold;

    @Value("${solesonic.llm.retrieval.similarity-threshold.user}")
    private Double defaultUserSimilarityThreshold;

    @Value("${solesonic.llm.retrieval.similarity-threshold.global}")
    private Double defaultGlobalSimilarityThreshold;

    @Value("${solesonic.llm.embedding.max-query-chars}")
    private int maxQueryChars;

    /**
     * Folds a follow-up and the conversation into a standalone query before retrieval, for chats with
     * documents of their own. One extra task-model call per such turn; off until evaluated.
     */
    @Value("${solesonic.llm.retrieval.query-compression.enabled:false}")
    private boolean queryCompressionEnabled;

    /**
     * When the conversation tier finds nothing, how many of its chunks to take anyway, below the
     * threshold. Zero is off; see {@link ScopedDocumentRetriever.ScopedTier}.
     */
    @Value("${solesonic.llm.retrieval.chat-floor-top-k:0}")
    private int chatFloorTopK;

    /**
     * When a conversation's own documents total at most this many characters, every chunk of them is
     * given to the model in reading order instead of being searched by similarity. Zero is off.
     * <p>
     * Similarity search only finds a passage that resembles the question, and "explain this guide"
     * resembles nothing in the guide. 60,000 characters is roughly 15,000 tokens, well inside the
     * context of every chat model the suite routes to.
     */
    @Value("${solesonic.llm.retrieval.chat-whole-document.max-chars:60000}")
    private long chatWholeDocumentMaxChars;

    public VectorStoreService(VectorStore vectorStore,
                              VectorStoreRepository vectorStoreRepository,
                              UserPreferencesService userPreferencesService,
                              @Qualifier(RAG_TASK_CHAT_MODEL) OpenAiChatModel taskChatModel,
                              IngestedDocumentRepository ingestedDocumentRepository) {
        this.vectorStore = vectorStore;
        this.vectorStoreRepository = vectorStoreRepository;
        this.userPreferencesService = userPreferencesService;
        this.taskChatModel = taskChatModel;
        this.ingestedDocumentRepository = ingestedDocumentRepository;
    }

    /**
     * Builds the per-request RAG advisor, retrieving at conversation, user and global scope in that
     * order of precedence.
     * <p>
     * {@code chatId} may be null for a call that belongs to no conversation, in which case the
     * conversation tier is simply absent rather than filtered to nothing.
     * <p>
     * Every model call the advisor makes carries {@code llmApiKey}: the task clients as a request
     * header, since the advisor runs on a thread of its own, and the retriever's embeddings through
     * the scope it binds around each search.
     * <p>
     * Everything that makes a conversation's own documents easier to reach — follow-up compression,
     * the chat-tier floor, the document manifest in {@link ChatDocumentQueryAugmenter} — applies only
     * when the conversation has retrievable documents, so a chat without any behaves, and costs,
     * exactly as before. Compression and the floor are also off unless configured.
     * <p>
     * Only the default route and MCP prompt commands build this advisor. Tool, local-tool, agent and
     * sticky-agent routes do not retrieve at all; whether they should is an open product question.
     */
    @SuppressWarnings("unused")
    public Advisor retrievalAugmentationAdvisor(UUID userId, UUID chatId, LlmApiKey llmApiKey) {
        UserPreferences userPreferences = userPreferencesService.get(userId);

        List<String> chatDocumentNames = chatDocumentNames(userId, chatId);
        boolean hasChatDocuments = !chatDocumentNames.isEmpty();

        HistoryAwareQueryCompressor historyAwareQueryCompressor = new HistoryAwareQueryCompressor(
                queryCompressionEnabled,
                hasChatDocuments,
                () -> CompressionQueryTransformer.builder()
                        .chatClientBuilder(taskClientBuilder(llmApiKey))
                        .build());

        // Deferred: query expansion and reranking stay off until they are evaluated.
        MultiQueryExpander multiQueryExpander = MultiQueryExpander.builder()
                .chatClientBuilder(taskClientBuilder(llmApiKey))
                .numberOfQueries(EXPANSION_QUERIES)
                .build();

        LlmDocumentReranker documentReranker = new LlmDocumentReranker(taskClientBuilder(llmApiKey).build(), RERANK_TOP_N);

        return advisor(llmApiKey, tiers(userId, chatId, userPreferences, hasChatDocuments ? chatFloorTopK : 0,
                        hasChatDocuments),
                historyAwareQueryCompressor, chatDocumentNames);
    }

    /**
     * The advisor for a shared conversation, which every participant reads: the conversation's own
     * documents, whoever uploaded them, then the global corpus. Never the sender's personal tier, which
     * would put one person's library into a reply the whole room reads.
     * <p>
     * The thresholds are the configured defaults, not any one participant's preference. The manifest
     * names every completed document of the conversation, so the model can say a document exists even
     * when no passage matched, and compression and the floor apply once there is one, as in a private chat.
     */
    public Advisor sharedRetrievalAugmentationAdvisor(UUID chatId, LlmApiKey llmApiKey) {
        List<String> chatDocumentNames = sharedChatDocumentNames(chatId);
        boolean hasChatDocuments = !chatDocumentNames.isEmpty();

        HistoryAwareQueryCompressor historyAwareQueryCompressor = new HistoryAwareQueryCompressor(
                queryCompressionEnabled,
                hasChatDocuments,
                () -> CompressionQueryTransformer.builder()
                        .chatClientBuilder(taskClientBuilder(llmApiKey))
                        .build());

        log.debug("Retrieving at conversation and global scope for shared chat {}", chatId);

        ScopedDocumentRetriever.ScopedTier chatTier = tier(DocumentPrincipal.chat(chatId), defaultChatSimilarityThreshold);

        List<ScopedDocumentRetriever.ScopedTier> tiers = List.of(
                new ScopedDocumentRetriever.ScopedTier(chatTier.principal(), chatTier.filterExpression(),
                        chatTier.similarityThreshold(), hasChatDocuments ? chatFloorTopK : 0,
                        hasChatDocuments ? wholeTier(chatTier.principal()) : null),
                tier(DocumentPrincipal.global(), defaultGlobalSimilarityThreshold));

        return advisor(llmApiKey, tiers, historyAwareQueryCompressor, chatDocumentNames);
    }

    private Advisor advisor(LlmApiKey llmApiKey,
                            List<ScopedDocumentRetriever.ScopedTier> tiers,
                            HistoryAwareQueryCompressor historyAwareQueryCompressor,
                            List<String> chatDocumentNames) {
        ScopedDocumentRetriever scopedDocumentRetriever = new ScopedDocumentRetriever(vectorStore, RETRIEVAL_TOP_K, tiers, llmApiKey);

        return RetrievalAugmentationAdvisor.builder()
                .queryTransformers(historyAwareQueryCompressor, new TruncatingQueryTransformer(maxQueryChars))
                .documentRetriever(scopedDocumentRetriever)
                .documentPostProcessors(new RetrievalLoggingPostProcessor())
                .queryAugmenter(new ChatDocumentQueryAugmenter(chatDocumentNames))
                .build();
    }

    /**
     * The names of the documents this conversation can retrieve from: completed, carrying a
     * {@code RETRIEVE} grant to this chat. Derived from grants rather than from attachment chunk
     * counts, so a promoted or removed document is excluded and one uploaded straight to the chat is
     * included.
     * <p>
     * Retrieval must never fail a turn, so a failed lookup is treated as "no documents" — which is
     * exactly the previous behaviour.
     */
    private List<String> chatDocumentNames(UUID userId, UUID chatId) {
        if (chatId == null) {
            return List.of();
        }

        try {
            return ingestedDocumentRepository.findAllChatDocumentsManagedBy(userId.toString(), chatId.toString(),
                            DocumentStatus.COMPLETED, PageRequest.of(0, MANIFEST_DOCUMENTS))
                    .getContent().stream()
                    .map(IngestedDocument::getFileName)
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList();
        } catch (RuntimeException runtimeException) {
            log.warn("Could not list the documents of chat {}; retrieving without them: {}",
                    chatId, runtimeException.getMessage());

            return List.of();
        }
    }

    /**
     * {@link #chatDocumentNames} for a shared conversation: every participant's completed documents.
     */
    private List<String> sharedChatDocumentNames(UUID chatId) {
        try {
            return ingestedDocumentRepository.findAllChatDocuments(chatId.toString(), DocumentStatus.COMPLETED,
                            PageRequest.of(0, MANIFEST_DOCUMENTS))
                    .getContent().stream()
                    .map(IngestedDocument::getFileName)
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList();
        } catch (RuntimeException runtimeException) {
            log.warn("Could not list the documents of shared chat {}; retrieving without them: {}",
                    chatId, runtimeException.getMessage());

            return List.of();
        }
    }

    private ChatClient.Builder taskClientBuilder(LlmApiKey llmApiKey) {
        return ChatClient.builder(taskChatModel)
                .defaultOptions(OpenAiChatOptions.builder().customHeaders(llmApiKey.authorizationHeaders()));
    }

    /**
     * The scope tiers to search, most specific first.
     * <p>
     * Built with {@link FilterExpressionBuilder} against the metadata keys every ingestion path
     * stamps, which pgvector converts to a JSON path predicate over the {@code metadata} column.
     * The ids are compared as strings because that is how they are written — a UUID serialized into
     * JSON is a string, and a filter comparing against anything else matches nothing.
     */
    private List<ScopedDocumentRetriever.ScopedTier> tiers(UUID userId,
                                                           UUID chatId,
                                                           UserPreferences userPreferences,
                                                           int chatFloor,
                                                           boolean hasChatDocuments) {
        List<ScopedDocumentRetriever.ScopedTier> tiers = new ArrayList<>(3);

        if (chatId != null) {
            Double chatSimilarityThreshold = Optional.ofNullable(userPreferences.getChatSimilarityThreshold())
                    .orElse(defaultChatSimilarityThreshold);

            ScopedDocumentRetriever.ScopedTier chatTier = tier(DocumentPrincipal.chat(chatId), chatSimilarityThreshold);

            tiers.add(new ScopedDocumentRetriever.ScopedTier(chatTier.principal(), chatTier.filterExpression(),
                    chatTier.similarityThreshold(), chatFloor,
                    hasChatDocuments ? wholeTier(chatTier.principal()) : null));
        }

        Double userSimilarityThreshold = Optional.ofNullable(userPreferences.getUserSimilarityThreshold())
                .orElse(defaultUserSimilarityThreshold);

        tiers.add(tier(DocumentPrincipal.user(userId), userSimilarityThreshold));

        Double globalSimilarityThreshold = Optional.ofNullable(userPreferences.getGlobalSimilarityThreshold())
                .orElse(defaultGlobalSimilarityThreshold);

        tiers.add(tier(DocumentPrincipal.global(), globalSimilarityThreshold));

        return tiers;
    }

    /**
     * Loads every chunk {@code principal} can retrieve, in reading order, when they total at most
     * {@link #chatWholeDocumentMaxChars} characters; otherwise, or on any failure, nothing, which
     * sends the tier back to similarity search. Lazy, so it runs on the advisor's thread at retrieval
     * time like the search it replaces, and the size is checked before any content is loaded.
     * <p>
     * Each chunk is a copy marked {@link RetrievalMetadata#WHOLE_DOCUMENT} with its reading-order
     * position, so the augmenter presents it as part of a whole document, in order, rather than as a
     * matched passage.
     */
    private Supplier<List<Document>> wholeTier(DocumentPrincipal principal) {
        return () -> {
            if (chatWholeDocumentMaxChars <= 0) {
                return List.of();
            }

            try {
                long totalChars = vectorStoreRepository.totalContentLength(principal.key());

                if (totalChars == 0 || totalChars > chatWholeDocumentMaxChars) {
                    log.debug("Documents of {} total {} characters; searching them instead of including them in full",
                            principal.key(), totalChars);

                    return List.of();
                }

                List<VectorDocument> chunks = vectorStoreRepository.findAllByEntitlementInReadingOrder(principal.key());
                List<Document> wholeDocuments = new ArrayList<>(chunks.size());

                for (int position = 0; position < chunks.size(); position++) {
                    wholeDocuments.add(wholeDocumentChunk(chunks.get(position), position));
                }

                return wholeDocuments;
            } catch (RuntimeException runtimeException) {
                log.warn("Could not load the documents of {} in full; searching them instead: {}",
                        principal.key(), runtimeException.getMessage());

                return List.of();
            }
        };
    }

    private static Document wholeDocumentChunk(VectorDocument vectorDocument, int position) {
        Map<String, Object> metadata = new HashMap<>(
                vectorDocument.getMetadata() == null ? Map.of() : vectorDocument.getMetadata());
        metadata.put(RetrievalMetadata.WHOLE_DOCUMENT, position);

        return Document.builder()
                .id(vectorDocument.getId().toString())
                .text(Objects.requireNonNullElse(vectorDocument.getContent(), ""))
                .metadata(metadata)
                .build();
    }

    /**
     * One principal's tier: a single equality against {@link RetrievalMetadata#ENTITLEMENTS}.
     * <p>
     * A single {@code eq} rather than the two-key {@code and} each tier used to need, because a
     * chunk now names its audiences directly instead of carrying a scope plus whichever id that
     * scope implied. It still matches a chunk granted to several principals: pgvector renders this
     * as a jsonpath predicate and Postgres evaluates {@code @@} in lax mode, which unwraps the array
     * before comparing.
     */
    private static ScopedDocumentRetriever.ScopedTier tier(DocumentPrincipal principal, Double similarityThreshold) {
        Filter.Expression filterExpression = new FilterExpressionBuilder()
                .eq(ENTITLEMENTS, principal.key())
                .build();

        return new ScopedDocumentRetriever.ScopedTier(principal, filterExpression, similarityThreshold);
    }

    public void save(List<Document> documents) {
        try {
            vectorStore.accept(documents);
        } catch (Exception e) {
            log.error("Error saving vector", e);
            throw new RuntimeException(e);
        }
    }

    /**
     * The query is embedded on {@code llmApiKey}, the caller's own key.
     */
    public List<Document> findSimilarDocuments(VectorSearch vectorSearch, LlmApiKey llmApiKey) {
        SearchRequest searchRequest = SearchRequest.builder()
                .query(vectorSearch.query())
                .similarityThreshold(vectorSearch.similarityThreshold())
                .topK(vectorSearch.topK())
                .build();

        return LlmCredentialScope.asUser(llmApiKey, () -> vectorStore.similaritySearch(searchRequest));
    }

    public List<VectorDocument> findByIngestedDocumentId(UUID ingestedDocumentId) {
        return vectorStoreRepository.findByIngestedDocumentId(ingestedDocumentId.toString())
                .orElse(Collections.emptyList());
    }

    public boolean hasChunks(UUID ingestedDocumentId) {
        return vectorStoreRepository.existsChunkForDocument(ingestedDocumentId.toString());
    }

    public void delete(List<VectorDocument> vectorDocuments) {
        vectorStoreRepository.deleteAll(vectorDocuments);
    }

    public void delete(UUID ingestedDocumentId) {
        vectorStoreRepository.deleteById(ingestedDocumentId);
    }

    /**
     * Re-points every chunk of one document at a new audience, clearing the chat provenance that
     * would otherwise take it with the conversation it came from.
     * <p>
     * The keys are rendered to a JSON array here rather than by the caller, so the one place that
     * produces an entitlement key ({@code DocumentEntitlementService.retrievalKeys}) stays the one
     * place, and the array a chunk carries is written the same way whether it was stamped at
     * ingestion or rewritten by a promotion.
     */
    @Transactional
    public void promoteChunks(UUID ingestedDocumentId, List<String> entitlements) {
        if (entitlements.isEmpty()) {
            throw new IllegalArgumentException(
                    "Refusing to rewrite chunks of " + ingestedDocumentId + " to no entitlements at all");
        }

        String entitlementsJson = entitlements.stream()
                .map(entitlement -> "\"" + entitlement.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(Collectors.joining(",", "[", "]"));

        int updated = vectorStoreRepository.promoteChunks(ingestedDocumentId.toString(), entitlementsJson);

        log.info("Re-pointed {} chunk(s) of document {} at {}", updated, ingestedDocumentId, entitlements);
    }

    /**
     * Discards every chunk that came from one chat. Joins the caller's transaction so that a
     * conversation and the documents that were attached to it go together or not at all.
     */
    @Transactional
    public void deleteByChatId(UUID chatId) {
        int deleted = vectorStoreRepository.deleteByChatId(chatId.toString());

        if (deleted > 0) {
            log.info("Deleted {} vector store chunk(s) of chat {}", deleted, chatId);
        }
    }

    /**
     * Discards the chunks of one attachment, for a user removing a single document from a
     * conversation they are keeping.
     */
    @Transactional
    public void deleteByChatAttachmentId(UUID chatAttachmentId) {
        int deleted = vectorStoreRepository.deleteByChatAttachmentId(chatAttachmentId.toString());

        if (deleted > 0) {
            log.info("Deleted {} vector store chunk(s) of attachment {}", deleted, chatAttachmentId);
        }
    }
}
