package com.solesonic.service.scheduled;

import com.solesonic.model.scheduled.ScheduledAction;
import com.solesonic.service.approval.ApprovalCards;
import com.solesonic.service.approval.ApprovalCards.Card;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Asks the user to approve a prompt that will run without them. A reminder isn't asked about: it only shows the user their own text.
 */
@Component
public class ScheduledActionApproval {
    private final ApprovalCards approvalCards;

    public ScheduledActionApproval(ApprovalCards approvalCards) {
        this.approvalCards = approvalCards;
    }

    public boolean approved(UUID chatId, ScheduledAction draft, ZoneId zone) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("firstRun", ActionSchedule.describe(draft.getNextRunAt(), zone));
        fields.put("repeats", draft.getRepeats().label());
        fields.put("instructions", draft.getInstructions());

        return approvalCards.approved(chatId, new Card("scheduled_action.create", "Schedule \"" + draft.getTitle() + "\"?", draft.getTitle(), false, fields));
    }
}
