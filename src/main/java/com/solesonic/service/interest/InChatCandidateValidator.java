package com.solesonic.service.interest;

import com.solesonic.config.interest.InChatOfferSettings;
import com.solesonic.model.chat.history.ChatMessage;
import com.solesonic.model.interest.InChatCandidate;
import com.solesonic.model.interest.InChatCandidates;
import com.solesonic.model.memory.UserMemory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The code-side guard on what the extraction model proposes, independent of whether it obeyed the prompt.
 * A candidate counts only if one of its quotes really is in a message the user wrote in this conversation
 * and the model was shown, so a topic the model invented, or took from the assistant's reply, can never be
 * offered. A memory id counts only if it is one of the owner's memories the model was shown.
 */
@Component
public class InChatCandidateValidator {
    static final int MIN_EVIDENCE_CHARACTERS = 8;

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern EDGE_PUNCTUATION = Pattern.compile("^[\\p{Punct}\\s]+|[\\p{Punct}\\s]+$");

    public enum DropReason {
        BLANK_FIELD,
        LOW_CONFIDENCE,
        BLOCKED_TOPIC,
        NO_EVIDENCE
    }

    /**
     * @param candidate the best valid candidate, if any
     * @param drops     why each rejected candidate was rejected
     */
    public record Outcome(Optional<ValidInChatCandidate> candidate, List<DropReason> drops) {
    }

    private final double minConfidence;

    public InChatCandidateValidator(InChatOfferSettings inChatOfferSettings) {
        this.minConfidence = inChatOfferSettings.minConfidence();
    }

    /**
     * @param window  the user messages the model was shown, all from this conversation
     * @param shown   the memories the model was shown, all the owner's
     * @param blocked topic keys that must not be offered
     */
    public Outcome validate(InChatCandidates inChatCandidates,
                            List<ChatMessage> window,
                            Collection<UserMemory> shown,
                            Set<String> blocked) {
        if (inChatCandidates == null || inChatCandidates.candidates() == null) {
            return new Outcome(Optional.empty(), List.of());
        }

        Set<UUID> shownMemoryIds = shown.stream().map(UserMemory::getId).collect(Collectors.toSet());
        List<DropReason> drops = new ArrayList<>();
        List<ValidInChatCandidate> valid = new ArrayList<>();

        for (InChatCandidate candidate : inChatCandidates.candidates()) {
            if (candidate == null) {
                continue;
            }

            DropReason drop = check(candidate, window, shownMemoryIds, blocked, valid);

            if (drop != null) {
                drops.add(drop);
            }
        }

        return new Outcome(valid.stream().max(Comparator.comparingDouble(ValidInChatCandidate::confidence)), List.copyOf(drops));
    }

    private DropReason check(InChatCandidate candidate,
                             List<ChatMessage> window,
                             Set<UUID> shownMemoryIds,
                             Set<String> blocked,
                             List<ValidInChatCandidate> valid) {
        String topicKey = InterestText.topicKey(candidate.topicKey());
        String label = InterestText.singleLine(candidate.label(), InterestText.MAX_LABEL_CHARACTERS);
        String query = InterestText.singleLine(candidate.query(), InterestText.MAX_QUERY_CHARACTERS);
        String rationale = InterestText.singleLine(candidate.rationale(), InterestText.MAX_RATIONALE_CHARACTERS);

        if (topicKey == null || label == null || query == null || rationale == null) {
            return DropReason.BLANK_FIELD;
        }

        double confidence = clamp(candidate.confidence());

        if (confidence < minConfidence) {
            return DropReason.LOW_CONFIDENCE;
        }

        if (blocked.contains(topicKey)) {
            return DropReason.BLOCKED_TOPIC;
        }

        List<UUID> messageIds = evidencedMessageIds(candidate.evidence(), window);

        if (messageIds.isEmpty()) {
            return DropReason.NO_EVIDENCE;
        }

        List<UUID> memoryIds = candidate.memoryIds() == null ? List.of() : candidate.memoryIds().stream()
                .filter(Objects::nonNull)
                .filter(shownMemoryIds::contains)
                .distinct()
                .toList();

        valid.add(new ValidInChatCandidate(topicKey, label, query, rationale, confidence, messageIds, memoryIds));

        return null;
    }

    /**
     * The messages, in window order, that contain at least one of the quotes. Matching ignores case,
     * curly quotes, runs of whitespace and punctuation at the quote's ends, and nothing else.
     */
    static List<UUID> evidencedMessageIds(List<String> evidence, List<ChatMessage> window) {
        if (evidence == null || evidence.isEmpty()) {
            return List.of();
        }

        List<String> quotes = evidence.stream()
                .map(InChatCandidateValidator::normalized)
                .filter(quote -> quote.length() >= MIN_EVIDENCE_CHARACTERS)
                .toList();

        Set<UUID> messageIds = new LinkedHashSet<>();

        for (ChatMessage message : window) {
            String text = normalized(message.getMessage());

            if (quotes.stream().anyMatch(text::contains)) {
                messageIds.add(message.getId());
            }
        }

        return List.copyOf(messageIds);
    }

    static String normalized(String text) {
        if (text == null) {
            return "";
        }

        String straightQuotes = text.replace('‘', '\'')
                .replace('’', '\'')
                .replace('“', '"')
                .replace('”', '"');

        String collapsed = WHITESPACE.matcher(straightQuotes.toLowerCase(Locale.ROOT)).replaceAll(" ");

        return EDGE_PUNCTUATION.matcher(collapsed).replaceAll("");
    }

    private static double clamp(Double confidence) {
        if (confidence == null || confidence.isNaN()) {
            return 0;
        }

        return Math.clamp(confidence, 0.0, 1.0);
    }
}
