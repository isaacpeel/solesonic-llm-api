package com.solesonic.model.interest;

import java.util.List;

/**
 * The extraction model's answer: at most one candidate is asked for, an empty list when nothing qualifies.
 */
public record InChatCandidates(List<InChatCandidate> candidates) {
}
