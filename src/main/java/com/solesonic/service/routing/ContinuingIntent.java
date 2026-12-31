package com.solesonic.service.routing;

import org.apache.commons.lang3.StringUtils;
import org.springaicommunity.typesafe.question.Noul;

import java.util.Map;

/**
 * Whether a message goes on with what an expert said last, though its task is finished: "close the first two" after a list of issues.
 * <p>
 * On 80 labelled messages (2026-12-31) kev missed 1 of the 40 that do and passed none of the other 40 at 0.5. Taken as one more
 * candidate beside the experts' own intents, 97 of 98 messages went to the right place, 18 of which change to another expert
 * (~/plans/solesonic-llm-api/intent-based-agent-routing/routing-calibration).
 */
final class ContinuingIntent {
    static final double THRESHOLD = 0.5;
    static final int MAX_REPLY_CHARACTERS = 2000;

    static final Noul CONTINUING = Noul.builder()
            .instructions("Is the user's message a follow-up to the expert's last reply?")
            .whenTrue("a request to do something with what the reply shows, to change or add to it, or a further question about the "
                    + "same subject")
            .whenFalse("anything else: thanks or small talk, a question or request about another subject, or one that makes sense "
                    + "without the reply and has nothing to do with it")
            .build();

    private ContinuingIntent() {
    }

    static Intent of(String agentName, String lastReply) {
        return Intent.match("continuing", CONTINUING, THRESHOLD,
                Map.of("expert", agentName, "expert_reply", StringUtils.abbreviate(lastReply, MAX_REPLY_CHARACTERS)));
    }
}
