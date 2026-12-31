package com.solesonic.service.routing;

import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.service.decision.DecisionModel;
import com.solesonic.service.llm.LlmCredentialScope;
import org.springaicommunity.typesafe.question.Noul;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.stream.Collectors;

/**
 * Asks the decision model every intent of a message: all that are about the message alone in one call, and those with a state of
 * their own in a call beside it. Separate questions in one call score as they do alone (250 labelled messages, 2026-12-31: at
 * most 0.013 apart), but one question that covers two intents scores worse.
 * <p>
 * Blocking; call it inside the turn's {@link LlmCredentialScope}, which carries the user's key. An intent that got no
 * answer is missing from the result.
 */
@Service
public class IntentClassifier {
    private static final String MESSAGE = "message";

    private static final Executor VIRTUAL_THREADS = task -> Thread.ofVirtual().name("intent-classifier").start(task);

    private final DecisionModel decisionModel;

    public IntentClassifier(DecisionModel decisionModel) {
        this.decisionModel = decisionModel;
    }

    /**
     * The probability of yes by intent id.
     */
    public Map<String, Double> classify(String message, Collection<Intent> intents) {
        Map<Map<String, ?>, List<Intent>> byState = new LinkedHashMap<>();
        intents.forEach(intent -> byState.computeIfAbsent(intent.state(), _ -> new ArrayList<>()).add(intent));

        List<CompletableFuture<Map<String, Double>>> calls = byState.entrySet().stream()
                .map(group -> onUsersKey(message, group.getKey(), group.getValue()))
                .toList();

        Map<String, Double> answers = new HashMap<>();
        calls.forEach(call -> answers.putAll(call.join()));

        return answers;
    }

    /**
     * The scope that carries the key reaches only the thread that bound it.
     */
    private CompletableFuture<Map<String, Double>> onUsersKey(String message, Map<String, ?> intentState, List<Intent> intents) {
        Optional<LlmApiKey> userKey = LlmCredentialScope.userKey();
        Map<String, Object> state = new LinkedHashMap<>(intentState);
        state.put(MESSAGE, message);

        Map<String, Noul> questions = intents.stream().collect(Collectors.toMap(Intent::id, Intent::question));

        return CompletableFuture.supplyAsync(() -> userKey
                .map(key -> LlmCredentialScope.asUser(key, () -> decisionModel.probabilities("routing", state, questions)))
                .orElseGet(() -> decisionModel.probabilities("routing", state, questions)), VIRTUAL_THREADS);
    }
}
