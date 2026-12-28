package com.solesonic.service.decision;

import org.springaicommunity.typesafe.TypeSafeClient;
import org.springaicommunity.typesafe.question.Noul;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.OptionalDouble;

/**
 * Yes/no questions to the decision model (kev-serv): a probability, or nothing when the model is off, down, slow
 * or refuses. Callers decide what nothing means; it never fails a turn.
 * <p>
 * Blocking. Call it inside the turn's {@link com.solesonic.service.llm.LlmCredentialScope}: the request carries
 * the user's key from there.
 */
@Service
public class DecisionModel {
    private static final Logger log = LoggerFactory.getLogger(DecisionModel.class);

    private static final String ANSWER = "answer";

    private final TypeSafeClient decisionClient;
    private final boolean enabled;

    public DecisionModel(TypeSafeClient decisionClient, @Value("${solesonic.decision.model}") String model) {
        this.decisionClient = decisionClient;
        this.enabled = !model.isBlank();
    }

    /**
     * The probability of yes to {@code question} about {@code state}.
     *
     * @param purpose what is being decided, for the log line
     */
    public OptionalDouble probability(String purpose, Map<String, ?> state, Noul question) {
        if (!enabled) {
            return OptionalDouble.empty();
        }

        long startedAt = System.nanoTime();

        try {
            double probability = decisionClient.systemOne(state, Map.of(ANSWER, question)).noulValue(ANSWER);

            log.info("Decision model answered {} = {} in {} ms", purpose, String.format("%.2f", probability),
                    elapsedMillis(startedAt));

            return OptionalDouble.of(probability);
        } catch (RuntimeException runtimeException) {
            log.warn("Decision model gave no answer for {} after {} ms: {}: {}", purpose, elapsedMillis(startedAt),
                    runtimeException.getClass().getSimpleName(), runtimeException.getMessage());

            return OptionalDouble.empty();
        }
    }

    private static long elapsedMillis(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }
}
