package com.solesonic.service.rag;

import org.jspecify.annotations.NullMarked;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.generation.augmentation.ContextualQueryAugmenter;
import org.springframework.ai.rag.generation.augmentation.QueryAugmenter;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import static com.solesonic.model.rag.RetrievalMetadata.FILE_NAME;
import static com.solesonic.model.rag.RetrievalMetadata.WHOLE_DOCUMENT;

/**
 * Keeps the model aware of the documents attached to the conversation on every turn, not just the
 * one they were sent on.
 * <p>
 * Without this the model hears about an attachment once, in the attachment note of the send turn,
 * and never again: retrieved passages are not stored in chat memory, and an empty retrieval with
 * {@code allowEmptyContext} leaves no trace that a document exists — so on a later turn it may deny
 * having one. Implemented here, at the advisor, so every route that retrieves gets it (the default
 * route and MCP prompt commands build their prompts differently; a system-prompt manifest would
 * miss the second).
 * <ul>
 *   <li>No documents of its own: exactly what {@link ContextualQueryAugmenter} did before.</li>
 *   <li>Passages retrieved: the context block, naming the conversation's documents, and told it may
 *       be unrelated — the chat floor can surface a passage below the similarity threshold, and the
 *       model must not cite one that does not bear on the question.</li>
 *   <li>The conversation's documents included in full (small enough for
 *       {@code VectorStoreService} to skip the search): their text, one header per file, then any
 *       passages from the other tiers marked as possibly unrelated.</li>
 *   <li>Nothing retrieved: a note naming the documents, saying their text is not in this message
 *       and must not be guessed at, then the question. The note comes first because a model reading
 *       the question first answered it from the file name and ignored the note after it.</li>
 * </ul>
 * Only the last user message sent to the model is rewritten. Chat memory has already stored the
 * original text by then: its advisor runs first.
 */
@NullMarked
public class ChatDocumentQueryAugmenter implements QueryAugmenter {

    static final PromptTemplate CONTEXT_TEMPLATE = new PromptTemplate("""
            Context information is below. It may come from the documents attached to this conversation \
            ({documents}) or from the user's knowledge base, and it may be unrelated to the query.

            ---------------------
            {context}
            ---------------------

            Use the context only where it is relevant to the query. Where it is relevant, answer from it and \
            do not contradict it. Where it is not, ignore it and answer the query normally.
            Avoid statements like "Based on the context..." or "The provided information...".

            Query: {query}

            Answer:
            """);

    static final PromptTemplate WHOLE_DOCUMENTS_TEMPLATE = new PromptTemplate("""
            Below is the full text of the documents attached to this conversation ({documents}), in reading order.

            =====================
            {wholeDocuments}
            =====================
            {otherContext}
            Answer the query from these documents where it is about them, and do not contradict them. \
            Where it is not about them, answer the query normally.
            Avoid statements like "Based on the context..." or "The provided information...".

            Query: {query}

            Answer:
            """);

    static final String OTHER_CONTEXT_BLOCK = """

            Other context from the user's knowledge base is below. It may be unrelated to the query; \
            use it only where it is relevant.

            ---------------------
            %s
            ---------------------
            """;

    static final PromptTemplate NOTHING_RETRIEVED_TEMPLATE = new PromptTemplate("""
            (Note for the assistant: this conversation has these attached documents: {documents}. \
            Their text is NOT included with this message, because no passage from them matched it. \
            Do not describe, summarize, quote or guess at what they contain. If the message is about \
            them, say you could not find the part of the document it refers to, and ask the user which \
            topic or section they want. Otherwise, ignore this note and answer normally.)

            {query}
            """);

    static final int MAX_NAME_LENGTH = 120;

    private final List<String> documentNames;
    private final QueryAugmenter withoutDocuments;

    /**
     * @param documentNames the conversation's own retrievable documents; empty for a conversation
     *                      with none, which keeps the previous behaviour exactly
     */
    public ChatDocumentQueryAugmenter(List<String> documentNames) {
        this.documentNames = List.copyOf(documentNames);
        this.withoutDocuments = ContextualQueryAugmenter.builder()
                .allowEmptyContext(true)
                .build();
    }

    @Override
    public Query augment(Query query, List<Document> documents) {
        if (documentNames.isEmpty()) {
            return withoutDocuments.augment(query, documents);
        }

        String names = documentNames.stream()
                .map(name -> "\"" + displayName(name) + "\"")
                .collect(Collectors.joining(", "));

        if (documents.isEmpty()) {
            return query.mutate()
                    .text(NOTHING_RETRIEVED_TEMPLATE.render(Map.of("query", query.text(), "documents", names)))
                    .build();
        }

        // Back into reading order: the advisor's joiner re-sorts documents by score, which these lack.
        List<Document> wholeDocuments = documents.stream()
                .filter(ChatDocumentQueryAugmenter::isWhole)
                .sorted(Comparator.comparingInt(ChatDocumentQueryAugmenter::wholePosition))
                .toList();

        if (!wholeDocuments.isEmpty()) {
            List<Document> otherDocuments = documents.stream().filter(document -> !isWhole(document)).toList();

            String otherContext = otherDocuments.isEmpty() ? "" : OTHER_CONTEXT_BLOCK.formatted(joinText(otherDocuments));

            return query.mutate()
                    .text(WHOLE_DOCUMENTS_TEMPLATE.render(Map.of(
                            "query", query.text(),
                            "documents", names,
                            "wholeDocuments", wholeDocumentText(wholeDocuments),
                            "otherContext", otherContext)))
                    .build();
        }

        String context = joinText(documents);

        return query.mutate()
                .text(CONTEXT_TEMPLATE.render(Map.of("query", query.text(), "context", context, "documents", names)))
                .build();
    }

    private static boolean isWhole(Document document) {
        return document.getMetadata().get(WHOLE_DOCUMENT) instanceof Number;
    }

    private static int wholePosition(Document document) {
        return ((Number) document.getMetadata().get(WHOLE_DOCUMENT)).intValue();
    }

    private static String joinText(List<Document> documents) {
        return documents.stream()
                .map(Document::getText)
                .filter(Objects::nonNull)
                .collect(Collectors.joining(System.lineSeparator()));
    }

    /**
     * The chunks in reading order, with a header each time the file changes, so the model can tell
     * one document from the next.
     */
    static String wholeDocumentText(List<Document> wholeDocuments) {
        List<String> parts = new ArrayList<>();
        Object currentFile = null;

        for (Document document : wholeDocuments) {
            Object fileName = document.getMetadata().getOrDefault(FILE_NAME, "attached document");

            if (!fileName.equals(currentFile)) {
                parts.add((currentFile == null ? "" : System.lineSeparator())
                        + "--- Document: \"" + displayName(fileName.toString()) + "\" ---");
                currentFile = fileName;
            }

            parts.add(Objects.requireNonNullElse(document.getText(), ""));
        }

        return String.join(System.lineSeparator(), parts);
    }

    /**
     * A file name is the uploader's own text. It is rendered as a template value (never parsed), but
     * it still lands in instructions to the model, so quotes and control characters that could close
     * the quoted name or start a new line are dropped, and the length is capped.
     */
    static String displayName(String fileName) {
        String cleaned = fileName.replaceAll("[\\p{Cntrl}\"`]", " ").replaceAll("\\s+", " ").strip();

        return cleaned.length() <= MAX_NAME_LENGTH ? cleaned : cleaned.substring(0, MAX_NAME_LENGTH) + "...";
    }
}
