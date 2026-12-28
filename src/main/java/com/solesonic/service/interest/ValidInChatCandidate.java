package com.solesonic.service.interest;

import java.util.List;
import java.util.UUID;

/**
 * A candidate that passed {@link InChatCandidateValidator}: every field single-line and within its limit,
 * at least one quote found in a user message the model was shown, and every memory id one of the owner's.
 *
 * @param messageIds the user messages the quotes were found in
 */
public record ValidInChatCandidate(String topicKey,
                                   String label,
                                   String query,
                                   String rationale,
                                   double confidence,
                                   List<UUID> messageIds,
                                   List<UUID> memoryIds) {
}
