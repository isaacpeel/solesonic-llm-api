package com.solesonic.service.interest;

import com.solesonic.model.chat.history.ChatMessage;
import com.solesonic.model.interest.InChatCandidate;
import com.solesonic.model.interest.InChatCandidates;
import com.solesonic.model.memory.MemoryKind;
import com.solesonic.model.memory.MemoryStatus;
import com.solesonic.model.memory.UserMemory;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class InChatCandidateValidatorTest {
    private static final UUID USER_ID = UUID.randomUUID();

    private final InChatCandidateValidator validator = new InChatCandidateValidator(InChatOfferSettingsFixture.settings());

    private final ChatMessage first = message("Can you explain how DRS works?");
    private final ChatMessage second = message("I follow every Formula 1 race, and Ferrari is my team.");
    private final List<ChatMessage> window = List.of(first, second);

    @Test
    void aQuoteFoundInAUserMessageBacksTheCandidate() {
        InChatCandidateValidator.Outcome outcome = validate(candidate("I follow every Formula 1 race"));

        assertThat(outcome.candidate()).hasValueSatisfying(valid -> {
            assertThat(valid.topicKey()).isEqualTo("sports.formula-1");
            assertThat(valid.label()).isEqualTo("Formula 1");
            assertThat(valid.messageIds()).containsExactly(second.getId());
        });
        assertThat(outcome.drops()).isEmpty();
    }

    @Test
    void aQuoteMatchesRegardlessOfCaseCurlyQuotesWhitespaceAndEdgePunctuation() {
        ChatMessage curly = message("Honestly — Ferrari’s   my team  since 2004!");

        InChatCandidateValidator.Outcome outcome = validator.validate(
                new InChatCandidates(List.of(candidate("\"ferrari's my team since 2004.\""))), List.of(curly), List.of(), Set.of());

        assertThat(outcome.candidate()).isPresent();
    }

    @Test
    void aParaphraseIsNoEvidence() {
        InChatCandidateValidator.Outcome outcome = validate(candidate("the user loves Formula 1 racing"));

        assertThat(outcome.candidate()).isEmpty();
        assertThat(outcome.drops()).containsExactly(InChatCandidateValidator.DropReason.NO_EVIDENCE);
    }

    @Test
    void aQuoteFromTheAssistantsReplyIsNoEvidence() {
        InChatCandidateValidator.Outcome outcome = validate(candidate("Here are this weekend's Formula 1 standings"));

        assertThat(outcome.candidate()).isEmpty();
        assertThat(outcome.drops()).containsExactly(InChatCandidateValidator.DropReason.NO_EVIDENCE);
    }

    @Test
    void aQuoteTooShortToMeanAnythingIsNoEvidence() {
        InChatCandidateValidator.Outcome outcome = validate(candidate("I", "race"));

        assertThat(outcome.candidate()).isEmpty();
        assertThat(outcome.drops()).containsExactly(InChatCandidateValidator.DropReason.NO_EVIDENCE);
    }

    @Test
    void noQuotesAtAllIsNoEvidence() {
        InChatCandidate withoutEvidence = new InChatCandidate("sports.formula-1", "Formula 1", "Formula 1 news", "You follow it", 0.9,
                null, List.of());

        assertThat(validate(withoutEvidence).drops()).containsExactly(InChatCandidateValidator.DropReason.NO_EVIDENCE);
    }

    @Test
    void lowConfidenceIsDropped() {
        InChatCandidate unsure = new InChatCandidate("sports.formula-1", "Formula 1", "Formula 1 news", "You follow it", 0.79,
                List.of("I follow every Formula 1 race"), List.of());

        assertThat(validate(unsure).drops()).containsExactly(InChatCandidateValidator.DropReason.LOW_CONFIDENCE);
    }

    @Test
    void aBlockedTopicIsDroppedHoweverItWasSpelled() {
        InChatCandidate spelledDifferently = new InChatCandidate(" Sports/Formula 1 ", "Formula 1", "Formula 1 news", "You follow it", 0.9,
                List.of("I follow every Formula 1 race"), List.of());

        InChatCandidateValidator.Outcome outcome = validator.validate(new InChatCandidates(List.of(spelledDifferently)), window, List.of(),
                Set.of("sports-formula-1"));

        assertThat(outcome.drops()).containsExactly(InChatCandidateValidator.DropReason.BLOCKED_TOPIC);
    }

    @Test
    void aBlankFieldIsDropped() {
        InChatCandidate blankLabel = new InChatCandidate("sports.formula-1", "  ", "Formula 1 news", "You follow it", 0.9,
                List.of("I follow every Formula 1 race"), List.of());

        assertThat(validate(blankLabel).drops()).containsExactly(InChatCandidateValidator.DropReason.BLANK_FIELD);
    }

    @Test
    void onlyMemoriesTheModelWasShownAreKept() {
        UserMemory shown = memory();
        InChatCandidate citing = new InChatCandidate("sports.formula-1", "Formula 1", "Formula 1 news", "You follow it", 0.9,
                List.of("I follow every Formula 1 race"), List.of(shown.getId(), UUID.randomUUID()));

        InChatCandidateValidator.Outcome outcome = validator.validate(new InChatCandidates(List.of(citing)), window, List.of(shown), Set.of());

        assertThat(outcome.candidate()).hasValueSatisfying(valid -> assertThat(valid.memoryIds()).containsExactly(shown.getId()));
    }

    @Test
    void theMostConfidentValidCandidateWins() {
        InChatCandidate ferrari = new InChatCandidate("sports.ferrari", "Ferrari", "Scuderia Ferrari news", "Your team", 0.95,
                List.of("Ferrari is my team"), List.of());

        InChatCandidateValidator.Outcome outcome = validator.validate(
                new InChatCandidates(List.of(candidate("I follow every Formula 1 race"), ferrari)), window, List.of(), Set.of());

        assertThat(outcome.candidate()).hasValueSatisfying(valid -> assertThat(valid.label()).isEqualTo("Ferrari"));
    }

    @Test
    void nothingProposedIsNoCandidateAndNoDrop() {
        InChatCandidateValidator.Outcome outcome = validator.validate(new InChatCandidates(List.of()), window, List.of(), Set.of());

        assertThat(outcome.candidate()).isEmpty();
        assertThat(outcome.drops()).isEmpty();
        assertThat(validator.validate(null, window, List.of(), Set.of()).candidate()).isEmpty();
    }

    private InChatCandidateValidator.Outcome validate(InChatCandidate candidate) {
        return validator.validate(new InChatCandidates(List.of(candidate)), window, List.of(), Set.of());
    }

    private static InChatCandidate candidate(String... evidence) {
        return new InChatCandidate("sports.formula-1", "Formula 1", "Formula 1 race results", "You follow every race.", 0.9,
                Arrays.asList(evidence), List.of());
    }

    static ChatMessage message(String text) {
        ChatMessage message = new ChatMessage();
        message.setId(UUID.randomUUID());
        message.setMessage(text);
        return message;
    }

    private static UserMemory memory() {
        UserMemory memory = new UserMemory();
        memory.setId(UUID.randomUUID());
        memory.setUserId(USER_ID);
        memory.setKind(MemoryKind.PREFERENCE);
        memory.setStatus(MemoryStatus.ACTIVE);
        memory.setContent("Supports Ferrari");
        return memory;
    }
}
