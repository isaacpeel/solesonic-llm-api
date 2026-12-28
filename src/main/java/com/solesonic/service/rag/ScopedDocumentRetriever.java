package com.solesonic.service.rag;

import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.rag.DocumentPrincipal;
import com.solesonic.service.llm.LlmCredentialScope;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Retrieves from one vector store for several principals in precedence order, most specific first.
 * <p>
 * Every principal's material shares a table and they are told apart entirely by the
 * {@code entitlements} metadata key, so a tier is nothing more than a metadata filter. Each tier
 * runs as its own similarity search because one search with a disjunctive filter would rank purely
 * by distance — a conversation's own attached document would then compete with the whole global
 * knowledge base on similarity alone, and lose whenever the global corpus happened to phrase
 * something closer to the question.
 * <p>
 * Precedence is a waterfall over a shared budget: the most specific tier takes what it can from
 * {@code topK}, the next takes what is left, and so on. That makes precedence mean two things at
 * once, both of which are wanted — a conversation's own chunk is preferentially <em>included</em>
 * when the budget is tight, and preferentially <em>ordered</em> first in what is handed downstream.
 * <p>
 * <strong>De-duplicated by document id.</strong> This was previously unnecessary and is now
 * required: a chunk used to carry exactly one scope, which made the tiers mutually exclusive by
 * construction, but {@code entitlements} is a list and a chunk granted to both a conversation and a
 * user matches two tiers. Without this, such a chunk would be returned twice, consuming two of the
 * {@code topK} budget and reaching the model as a duplicated passage. The first tier to match wins,
 * which is also the most specific one — so de-duplication preserves the precedence rather than
 * fighting it.
 * <p>
 * The query is embedded on the user's own key. Retrieval runs on the advisor's thread, not the one
 * that built this retriever, so the scope is bound here around the searches rather than by the caller.
 */
@NullMarked
public class ScopedDocumentRetriever implements DocumentRetriever {
    private static final Logger log = LoggerFactory.getLogger(ScopedDocumentRetriever.class);

    private final VectorStore vectorStore;
    private final int topK;
    private final List<ScopedTier> scopedTiers;
    private final LlmApiKey llmApiKey;

    /**
     * One scope's filter and similarity threshold, plus the scope itself for logging.
     * <p>
     * The threshold lives per tier rather than shared across all of them: a CHAT-scope chunk is
     * already narrowed to this exact conversation by its filter, which is a much stronger relevance
     * signal than "somewhere in the global corpus," so it can tolerate a looser bar than USER or
     * GLOBAL, where the threshold is doing real precision work over a much larger pool.
     * <p>
     * {@code floorTopK} is the conversation tier's floor: when its normal search finds nothing, it is
     * searched once more with no threshold for up to this many chunks (within the remaining budget).
     * A vague follow-up such as "summarize this" rarely clears any threshold against the document it
     * is about. Zero turns it off, which is every tier's default.
     * <p>
     * {@code wholeTier}, when set, is asked first for every chunk of the tier in reading order. A
     * non-empty answer is used instead of the search: the tier's documents are small enough to give
     * the model in full, so "explain this guide" sees the guide rather than whichever passages
     * happened to resemble those words. Those chunks do not count against {@code topK} — their
     * supplier has already capped their size — so the tiers after it keep their whole budget. An empty
     * answer (too large, nothing there, or a failed lookup) falls through to the search and floor.
     */
    public record ScopedTier(DocumentPrincipal principal,
                             Filter.Expression filterExpression,
                             Double similarityThreshold,
                             int floorTopK,
                             @Nullable Supplier<List<Document>> wholeTier) {

        /**
         * A tier with no floor.
         */
        public ScopedTier(DocumentPrincipal principal, Filter.Expression filterExpression, Double similarityThreshold) {
            this(principal, filterExpression, similarityThreshold, 0, null);
        }

        /**
         * A tier that is always searched.
         */
        public ScopedTier(DocumentPrincipal principal, Filter.Expression filterExpression, Double similarityThreshold,
                          int floorTopK) {
            this(principal, filterExpression, similarityThreshold, floorTopK, null);
        }
    }

    public ScopedDocumentRetriever(VectorStore vectorStore,
                                   int topK,
                                   List<ScopedTier> scopedTiers,
                                   LlmApiKey llmApiKey) {
        this.vectorStore = vectorStore;
        this.topK = topK;
        this.scopedTiers = List.copyOf(scopedTiers);
        this.llmApiKey = llmApiKey;
    }

    @Override
    public List<Document> retrieve(Query query) {
        return LlmCredentialScope.asUser(llmApiKey, () -> retrieveTiers(query));
    }

    private List<Document> retrieveTiers(Query query) {
        List<Document> retrieved = new ArrayList<>(topK);
        Set<String> seen = new LinkedHashSet<>();
        int searched = 0;

        for (ScopedTier scopedTier : scopedTiers) {
            List<Document> wholeDocuments = scopedTier.wholeTier() == null ? List.of() : scopedTier.wholeTier().get();

            if (!wholeDocuments.isEmpty()) {
                log.info("Included all {} chunk(s) of {} in full", wholeDocuments.size(), scopedTier.principal().key());

                for (Document wholeDocument : wholeDocuments) {
                    seen.add(wholeDocument.getId());
                    retrieved.add(wholeDocument);
                }

                continue;
            }

            int remaining = topK - searched;

            if (remaining <= 0) {
                log.info("Retrieval budget of {} spent before reaching {}", topK, scopedTier.principal().key());
                break;
            }

            List<Document> tierDocuments = search(query, scopedTier, scopedTier.similarityThreshold(), remaining);

            log.info("Retrieved {} document(s) for {}", tierDocuments.size(), scopedTier.principal().key());

            if (tierDocuments.isEmpty() && scopedTier.floorTopK() > 0) {
                // The filter is unchanged, so this can only ever surface this tier's own chunks.
                tierDocuments = search(query, scopedTier, 0.0, Math.min(scopedTier.floorTopK(), remaining));

                log.info("Floor retrieved {} document(s) for {} below its similarity threshold",
                        tierDocuments.size(), scopedTier.principal().key());
            }

            for (Document tierDocument : tierDocuments) {
                if (seen.add(tierDocument.getId())) {
                    retrieved.add(tierDocument);
                    searched++;
                }
            }
        }

        return retrieved;
    }

    private List<Document> search(Query query, ScopedTier scopedTier, double similarityThreshold, int topK) {
        return VectorStoreDocumentRetriever.builder()
                .vectorStore(vectorStore)
                .similarityThreshold(similarityThreshold)
                .topK(topK)
                .filterExpression(scopedTier.filterExpression())
                .build()
                .retrieve(query);
    }
}
