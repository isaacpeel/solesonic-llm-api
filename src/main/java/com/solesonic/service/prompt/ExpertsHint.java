package com.solesonic.service.prompt;

import com.solesonic.service.decision.DecisionModel;
import org.apache.commons.lang3.StringUtils;
import org.springaicommunity.typesafe.question.Noul;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * Whether a message likely needs the experts, so the system prompt can point the chat model at {@code ask_experts}.
 * <p>
 * Small chat models under-call tools. On 40 labelled messages (2026-12-10) {@code small} called {@code ask_experts}
 * for 11 of the 20 that needed it, mostly searching the web instead. The decision model (kev-serv) answers one
 * yes/no question about the message in tens of milliseconds; with the hint added at or above the threshold,
 * {@code small} called {@code ask_experts} for 17 of 20, and sent no more of the other 20 there. It is a hint, not a
 * route: the chat model still chooses, so a wrong guess costs little.
 * <p>
 * Qwen4 ({@code large}, which {@code auto} routes to) ignored that hint in the system prompt for all 16 expert questions
 * of a 26-message set (2026-12-14). The firmer {@link #LINE}, appended to the user message for the model call only
 * ({@code TrailingUserNoteAdvisor}), got 16 of 16 (32 of 32 over two runs), the other 10 unchanged.
 * <p>
 * Blocking; call it inside the turn's credential scope, which carries the user's key. No answer is no hint.
 */
@Service
public class ExpertsHint {

    static final String LINE = "**This message needs current or specialist information. Call ask_experts first, with a "
            + "question that stands on its own, before any web search. Use web search only if the experts can't answer.**";

    static final Noul NEEDS_EXPERTS = Noul.builder()
            .instructions("Does answering this message well need current or specialist information that an assistant "
                    + "should get from expert sources, such as recent sports results or schedules, news, product "
                    + "recommendations, travel rules, what's streaming or in theaters, restaurants, recipes or recent "
                    + "releases?")
            .whenTrue("a question about recent or live events, recommendations, prices, schedules, availability, or "
                    + "specialised advice")
            .whenFalse("a writing, coding, maths, translation or explanation task, a timeless fact, a joke, or small talk")
            .build();

    private final DecisionModel decisionModel;
    private final double threshold;

    public ExpertsHint(DecisionModel decisionModel, @Value("${solesonic.decision.experts-hint-threshold}") double threshold) {
        this.decisionModel = decisionModel;
        this.threshold = threshold;
    }

    public boolean applies(String message) {
        if (StringUtils.isBlank(message)) {
            return false;
        }

        return decisionModel.probability("experts hint", Map.of("message", message), NEEDS_EXPERTS).orElse(0.0) >= threshold;
    }
}
