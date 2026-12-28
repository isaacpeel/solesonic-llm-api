package com.solesonic.model.interest;

import java.util.List;
import java.util.UUID;

/**
 * A topic the extraction model read in one conversation, as it answered: nothing here is trusted until
 * {@code InChatCandidateValidator} has checked it.
 *
 * @param evidence  verbatim quotes from the user's own messages that show the interest
 * @param memoryIds the user's memories that corroborate it, if any
 */
public record InChatCandidate(String topicKey,
                              String label,
                              String query,
                              String rationale,
                              Double confidence,
                              List<String> evidence,
                              List<UUID> memoryIds) {
}
