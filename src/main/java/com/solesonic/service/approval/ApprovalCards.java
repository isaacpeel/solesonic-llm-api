package com.solesonic.service.approval;

import com.solesonic.model.chat.ElicitationEvent;
import com.solesonic.service.chat.events.ElicitationService;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.core.scheduler.Schedulers;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Asks the user to approve what an in-process tool is about to do, on the card that the deploy tools and the agents use.
 */
@Component
public class ApprovalCards {
    private static final String DECISION = "decision";
    private static final String CARD_ID = "interruptId";
    private static final String APPROVE = "approve";

    private final ElicitationService elicitationService;
    private final Clock clock;
    private final long timeoutSeconds;

    public ApprovalCards(ElicitationService elicitationService, Clock clock,
                         @Value("${solesonic.elicitation.timeout-seconds:600}") long timeoutSeconds) {
        this.elicitationService = elicitationService;
        this.clock = clock;
        this.timeoutSeconds = timeoutSeconds;
    }

    /**
     * @param type        what is proposed, which the UI picks its button labels by
     * @param message     the card's question
     * @param subject     what it is about, kept in the chat's history with the answer
     * @param destructive whether it removes something
     * @param fields      shown in this order; blank ones are left out by the UI
     */
    public record Card(String type, String message, String subject, boolean destructive, Map<String, Object> fields) {
    }

    /** Waits for the answer. Anything but an approval of this very card is a no. */
    public boolean approved(UUID chatId, Card card) {
        String cardId = "int_" + UUID.randomUUID().toString().replace("-", "");
        UUID elicitationId = elicitationService.prepareElicitation(chatId).elicitationId();

        elicitationService.emitElicitation(chatId, elicitationId,
                ElicitationEvent.form(chatId, elicitationId, card.message(), schema(cardId, card), Map.of("solesonic/interrupt", interrupt(cardId, card))));

        ElicitResult answer = elicitationService.awaitResultAsync(chatId, elicitationId)
                .subscribeOn(Schedulers.boundedElastic())
                .block();

        return answer != null && answer.action() == ElicitResult.Action.ACCEPT && answer.content() != null
                && APPROVE.equals(answer.content().get(DECISION)) && cardId.equals(answer.content().get(CARD_ID));
    }

    private Map<String, Object> interrupt(String cardId, Card card) {
        Map<String, Object> interrupt = new LinkedHashMap<>();
        interrupt.put("id", cardId);
        interrupt.put("kind", "approval");
        interrupt.put("message", card.message());
        interrupt.put("severity", card.destructive() ? "destructive" : "normal");
        interrupt.put("proposal", Map.of("type", card.type(), "fields", card.fields()));
        interrupt.put("editable", List.of());
        interrupt.put("expiresAt", clock.instant().plusSeconds(timeoutSeconds).truncatedTo(ChronoUnit.SECONDS).toString());
        interrupt.put("origin", List.of("izzy-bot"));

        return interrupt;
    }

    private static Map<String, Object> schema(String cardId, Card card) {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        DECISION, Map.of("type", "string", "title", "Decision", "oneOf", List.of(
                                Map.of("const", APPROVE, "title", "Approve"),
                                Map.of("const", "reject", "title", "Reject"))),
                        CARD_ID, Map.of("type", "string", "title", "For", "default", cardId, "oneOf", List.of(
                                Map.of("const", cardId, "title", card.subject())))),
                "required", List.of(DECISION, CARD_ID));
    }
}
