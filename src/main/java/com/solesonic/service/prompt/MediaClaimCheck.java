package com.solesonic.service.prompt;

import com.solesonic.service.decision.DecisionModel;
import com.solesonic.service.image.GeneratedImageService;
import org.apache.commons.lang3.StringUtils;
import org.springaicommunity.typesafe.question.Noul;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.UUID;

/**
 * Whether a turn has to be watched for a reply that claims an image or video nobody made, and whether a reply is one.
 * <p>
 * On 2026-12-26 Qwen4 answered 7 of 8 follow-ups such as "Give it tinted Windows" with "Here's the red truck with
 * tinted windows" and no {@code generate_image} call. Two yes/no questions to the decision model: the first about the
 * user's message, so only turns that ask for an image or video have their reply held back
 * ({@code MediaClaimAdvisor}); the second about the reply, so a question back to the user or a refusal is left alone.
 * <p>
 * Blocking; call it inside the turn's credential scope, which carries the user's key. No answer is a no.
 */
@Service
public class MediaClaimCheck {

    static final Noul ASKS_FOR_MEDIA = Noul.builder()
            .instructions("Does the user's message ask for a picture or a video to be made or changed? The note says "
                    + "whether a picture was already made in this conversation.")
            .whenTrue("asks for a picture, drawing, photo, artwork, video or animation; asks for another one; when a "
                    + "picture was already made, asks for a change to it, such as a different colour, detail, pose, style "
                    + "or background; or says that a picture asked for never appeared")
            .whenFalse("a question, a request for text, code, facts or advice, thanks or a remark about a picture, or a "
                    + "message unrelated to pictures and videos")
            .build();

    static final Noul CLAIMS_MEDIA = Noul.builder()
            .instructions("Does the assistant's reply say or imply that a picture or video has been made or changed, is "
                    + "being made, or is shown with the reply?")
            .whenTrue("presents a picture or video as ready, changed, on its way or shown here, such as 'Here's the truck "
                    + "with tinted windows' or 'Your video is being generated'")
            .whenFalse("asks the user something before making it, declines, says it failed or can't be done, only offers "
                    + "to make one, or is about something else")
            .build();

    private static final String PICTURE_MADE = "a picture was already made in this conversation";
    private static final String NO_PICTURE = "no picture has been made in this conversation";

    private final DecisionModel decisionModel;
    private final GeneratedImageService generatedImageService;
    private final double requestThreshold;
    private final double claimThreshold;

    public MediaClaimCheck(DecisionModel decisionModel,
                           GeneratedImageService generatedImageService,
                           @Value("${solesonic.decision.media-request-threshold}") double requestThreshold,
                           @Value("${solesonic.decision.media-claim-threshold}") double claimThreshold) {
        this.decisionModel = decisionModel;
        this.generatedImageService = generatedImageService;
        this.requestThreshold = requestThreshold;
        this.claimThreshold = claimThreshold;
    }

    public boolean asksForMedia(UUID chatId, String message) {
        if (StringUtils.isBlank(message)) {
            return false;
        }

        String note = generatedImageService.anyInChat(chatId) ? PICTURE_MADE : NO_PICTURE;

        return decisionModel.probability("media request", Map.of("message", message, "note", note), ASKS_FOR_MEDIA)
                .orElse(0.0) >= requestThreshold;
    }

    public boolean claimsMedia(String reply) {
        if (StringUtils.isBlank(reply)) {
            return false;
        }

        return decisionModel.probability("media claim", Map.of("reply", reply), CLAIMS_MEDIA).orElse(0.0) >= claimThreshold;
    }
}
