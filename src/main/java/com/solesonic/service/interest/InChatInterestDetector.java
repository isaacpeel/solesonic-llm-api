package com.solesonic.service.interest;

import com.solesonic.service.decision.DecisionModel;
import com.solesonic.service.llm.UserLlmKeyService;
import org.springaicommunity.typesafe.question.Noul;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.UUID;

/**
 * Stage 1 of the in-chat offer funnel: one yes/no question to the decision model (kev-serv) about the
 * user's recent messages, tens of milliseconds, so the extraction model is only asked about conversations
 * that plausibly show a lasting interest. Only the user's own words are shown: what the assistant brought
 * up is not evidence of what the user follows.
 * <p>
 * The question and the state's shape are the ones calibrated in
 * {@code ~/plans/solesonic-llm-api/in-chat-interest-offers/calibration}: change either and re-run it.
 */
@Service
public class InChatInterestDetector {
    static final String STATE_KEY = "messages";

    static final Noul LASTING_INTEREST = Noul.builder()
            .instructions("Do these messages show that the user personally follows, supports, owns, uses or keeps up with a "
                    + "public subject that has regular news coverage, such as a sports team or league, a company, a product, "
                    + "a technology, a place, a public figure or a hobby, so that they would want ongoing news about it?")
            .whenTrue("the user speaks of their own lasting engagement with a public subject: a team they support, a show "
                    + "or league they follow, a product or platform they own or build on, a place they live in, a hobby "
                    + "they practise")
            .whenFalse("a one-off factual question, a request for an explanation, writing, coding or maths help, small "
                    + "talk, or anything about the user's private life such as their health, family, money or work disputes")
            .build();

    private final DecisionModel decisionModel;
    private final UserLlmKeyService userLlmKeyService;

    public InChatInterestDetector(DecisionModel decisionModel, UserLlmKeyService userLlmKeyService) {
        this.decisionModel = decisionModel;
        this.userLlmKeyService = userLlmKeyService;
    }

    /**
     * The probability of a lasting interest, asked on the user's own key; empty when the decision model is
     * off, down, slow or refuses, which callers treat as no.
     *
     * @param messages the user's recent messages, oldest first
     */
    public OptionalDouble probability(UUID userId, List<String> messages) {
        if (messages.isEmpty()) {
            return OptionalDouble.empty();
        }

        return userLlmKeyService.asUser(userId,
                () -> decisionModel.probability("interest offer", Map.of(STATE_KEY, messages), LASTING_INTEREST));
    }
}
