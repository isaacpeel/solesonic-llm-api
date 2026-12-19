package com.solesonic.service.interest;

import com.solesonic.config.interest.InChatOfferSettings;
import com.solesonic.config.interest.InterestSettings;
import com.solesonic.model.interest.AgentType;
import com.solesonic.model.interest.InterestOffer;
import com.solesonic.model.interest.InterestScan;
import com.solesonic.model.interest.OfferChannel;
import com.solesonic.model.interest.OfferStatus;
import com.solesonic.repository.interest.InterestAgentRepository;
import com.solesonic.repository.interest.InterestOfferRepository;
import com.solesonic.repository.interest.InterestScanRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * Writes an in-chat offer, in one transaction that first locks the user's discovery row, which discovery
 * also locks to write its offers, so the two channels never both ask. Every limit is checked again under
 * that lock, since minutes may have passed since the gate: the chat asked once, one question open, the
 * backed-off cooldown, no agent or recent decline for the topic. The unique indexes are the last word: a
 * race that slips past these fails the insert, which the caller drops.
 */
@Service
public class InChatOfferWriter {
    private static final Logger log = LoggerFactory.getLogger(InChatOfferWriter.class);

    private final InterestScanRepository interestScanRepository;
    private final InterestOfferRepository interestOfferRepository;
    private final InterestAgentRepository interestAgentRepository;
    private final OfferBackoff offerBackoff;
    private final InterestSettings interestSettings;
    private final InChatOfferSettings inChatOfferSettings;
    private final Clock clock;

    public InChatOfferWriter(InterestScanRepository interestScanRepository,
                             InterestOfferRepository interestOfferRepository,
                             InterestAgentRepository interestAgentRepository,
                             OfferBackoff offerBackoff,
                             InterestSettings interestSettings,
                             InChatOfferSettings inChatOfferSettings,
                             Clock clock) {
        this.interestScanRepository = interestScanRepository;
        this.interestOfferRepository = interestOfferRepository;
        this.interestAgentRepository = interestAgentRepository;
        this.offerBackoff = offerBackoff;
        this.interestSettings = interestSettings;
        this.inChatOfferSettings = inChatOfferSettings;
        this.clock = clock;
    }

    /**
     * @return the offer written, or empty when a limit no longer allows one
     */
    @Transactional
    public Optional<InterestOffer> write(InChatTurn turn, ValidInChatCandidate candidate) {
        UUID userId = turn.userId();

        interestScanRepository.insertIfMissing(userId);

        Optional<InterestScan> locked = interestScanRepository.lockByUserId(userId);

        if (locked.isEmpty()) {
            return Optional.empty();
        }

        InterestScan interestScan = locked.get();
        ZonedDateTime now = ZonedDateTime.now(clock);
        String refusal = refusal(turn, candidate, interestScan, now);

        if (refusal != null) {
            log.info("In-chat offer for chat {} of user {} not written: {}", turn.chatId(), userId, refusal);
            return Optional.empty();
        }

        InterestOffer offer = new InterestOffer();
        offer.setUserId(userId);
        offer.setChannel(OfferChannel.CHAT);
        offer.setChatId(turn.chatId());
        offer.setAgentType(AgentType.NEWS);
        offer.setTopicKey(candidate.topicKey());
        offer.setLabel(candidate.label());
        offer.setQuery(candidate.query());
        offer.setRationale(candidate.rationale());
        offer.setSourceMemoryIds(candidate.memoryIds());
        offer.setSourceMessageIds(candidate.messageIds());
        offer.setConfidence(candidate.confidence());
        offer.setStatus(OfferStatus.PENDING);
        offer.setCreated(now);
        offer.setExpires(now.plus(inChatOfferSettings.offerTimeToLive()));

        InterestOffer saved = interestOfferRepository.saveAndFlush(offer);

        // Only last_offered: status and updated are discovery's claim bookkeeping.
        interestScan.setLastOffered(now);
        interestScanRepository.save(interestScan);

        return Optional.of(saved);
    }

    private String refusal(InChatTurn turn, ValidInChatCandidate candidate, InterestScan interestScan, ZonedDateTime now) {
        if (interestOfferRepository.existsByChatIdAndUserId(turn.chatId(), turn.userId())) {
            return "the chat was already asked";
        }

        if (interestOfferRepository.existsByUserIdAndStatus(turn.userId(), OfferStatus.PENDING)) {
            return "another offer is open";
        }

        if (!offerBackoff.allows(turn.userId(), interestScan.getLastOffered(), now)) {
            return "within the offer cooldown";
        }

        if (interestAgentRepository.existsByUserIdAndTopicKey(turn.userId(), candidate.topicKey())) {
            return "the user already follows the topic";
        }

        if (interestOfferRepository.findBlockedTopicKeys(turn.userId(), now.minus(interestSettings.declineCooldown()))
                .contains(candidate.topicKey())) {
            return "the topic was declined recently";
        }

        return null;
    }
}
