package com.solesonic.service.vision;

import com.solesonic.service.decision.DecisionModel;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springaicommunity.typesafe.question.Noul;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * Decides, from the user's own words, whether a plain chat message asks for an image to be generated.
 * <p>
 * When it does, the attached images are only inputs for {@code generate_image}, so the vision model
 * is never called for them. When it does not, they are described as always; if the chat model then
 * generates an image anyway, that vision call was unneeded, which is accepted.
 * <p>
 * The decision model (kev-serv) answers one yes/no question about the message, in tens of milliseconds and
 * without generated text to parse. On 28 labelled messages (2026-12-10) it got 27 right at any threshold from
 * 0.4 to 0.6 in ~65 ms, against 26 for the yes/no prompt it replaces on {@code small} (~150 ms) and a 402 ms
 * median on {@code auto} in production. Anything other than a clear yes, including no answer, is a no.
 * <p>
 * Blocking, and called inside the turn's credential scope, which is what carries the user's key.
 */
@Service
public class ImageGenerationRequestClassifier {
    private static final Logger log = LoggerFactory.getLogger(ImageGenerationRequestClassifier.class);

    static final Noul ASKS_FOR_AN_IMAGE = Noul.builder()
            .instructions("Does the user's message ask for an image or a video to be generated or edited?")
            .whenTrue("asks for a picture, drawing, photo or artwork to be made; for an attached image to be edited, "
                    + "restyled or changed, or a person or thing from it put into a new scene; or for a video, clip or "
                    + "animation, including animating an attached image")
            .whenFalse("a question about an image, a request to describe, read, translate or explain one, a complaint "
                    + "or remark about an earlier result, or a message unrelated to images")
            .build();

    private static final String ATTACHED = "the user attached an image";

    private final DecisionModel decisionModel;
    private final double threshold;

    public ImageGenerationRequestClassifier(DecisionModel decisionModel,
                                            @Value("${solesonic.decision.image-request-threshold}") double threshold) {
        this.decisionModel = decisionModel;
        this.threshold = threshold;
    }

    public boolean requestsImageGeneration(String userMessage) {
        if (StringUtils.isBlank(userMessage)) {
            log.info("No words to classify, not an image generation request");

            return false;
        }

        log.debug("Classifying whether this asks for an image to be generated: {}", userMessage);

        boolean requestsImageGeneration = decisionModel
                .probability("image generation request", Map.of("message", userMessage, "note", ATTACHED), ASKS_FOR_AN_IMAGE)
                .orElse(0.0) >= threshold;

        log.info("Image generation request = {} (threshold {})", requestsImageGeneration, threshold);

        return requestsImageGeneration;
    }
}
