package com.solesonic.service.decision;

import org.springaicommunity.typesafe.TypeSafeClient;
import org.springaicommunity.typesafe.question.Noul;
import org.springaicommunity.typesafe.response.SystemOneResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Yes/no questions to the decision model (kev-serv): a probability for each, or nothing when the model is off, down, slow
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
        Double probability = probabilities(purpose, state, Map.of(ANSWER, question)).get(ANSWER);

        return probability == null ? OptionalDouble.empty() : OptionalDouble.of(probability);
    }

    /**
     * The probability of yes to each of {@code questions} about {@code state}, by its name, all asked in one call. Empty when
     * there is no answer.
     *
     * @param purpose what is being decided, for the log line
     */
    public Map<String, Double> probabilities(String purpose, Map<String, ?> state, Map<String, Noul> questions) {
        if (!enabled || questions.isEmpty()) {
            return Map.of();
        }

        long startedAt = System.nanoTime();

        try {
            SystemOneResponse response = decisionClient.systemOne(state, questions);
            Map<String, Double> probabilities = new TreeMap<>();
            questions.keySet().forEach(name -> probabilities.put(name, response.noulValue(name)));

            log.info("Decision model answered {} = {} in {} ms", purpose, shown(probabilities), elapsedMillis(startedAt));

            return probabilities;
        } catch (RuntimeException runtimeException) {
            log.warn("Decision model gave no answer for {} after {} ms: {}: {}", purpose, elapsedMillis(startedAt),
                    runtimeException.getClass().getSimpleName(), runtimeException.getMessage());

            return Map.of();
        }
    }

    private static String shown(Map<String, Double> probabilities) {
        if (probabilities.size() == 1) {
            return String.format(Locale.ROOT, "%.2f", probabilities.values().iterator().next());
        }

        return probabilities.entrySet().stream()
                .map(answer -> String.format(Locale.ROOT, "%s %.2f", answer.getKey(), answer.getValue()))
                .collect(Collectors.joining(", "));
    }

    private static long elapsedMillis(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }
}
