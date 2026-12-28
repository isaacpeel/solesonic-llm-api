package com.solesonic.service.user;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.user.AvatarFraming;
import com.solesonic.service.llm.LlmCredentialScope;
import com.solesonic.service.llm.UserLlmKeyService;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.util.MimeType;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static com.solesonic.config.openai.VisionOpenAiConfig.VISION_CHAT_MODEL;
import static org.springframework.http.HttpStatus.BAD_GATEWAY;
import static org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY;

/**
 * Finds the face in an avatar photo with the vision model, so the client can frame a square
 * portrait around it. The model only locates; the crop is made from the original pixels, so the
 * face is never redrawn.
 * <p>
 * The client sends the photo padded to exactly 1000 by 1000 pixels. That makes the two coordinate
 * conventions vision models answer in, pixels of the image and 0–1000 relative, the same numbers,
 * so either reads correctly. A tight face box is asked for, not head and shoulders, because models
 * locate faces reliably and the client derives the portrait framing from it.
 * <p>
 * The call is made on the user's own model key, like every model call made for a user: outside a
 * credential scope {@code UserLlmKeyInterceptor} refuses it before it leaves.
 */
@Service
public class AvatarFramingService {
    private static final Logger log = LoggerFactory.getLogger(AvatarFramingService.class);

    static final int MAX_DECODED_BYTES = 2 * 1024 * 1024;

    private static final double RELATIVE_SCALE = 1000.0;
    private static final double MIN_BOX_FRACTION = 0.02;

    static final String INSTRUCTION = """
            Find the face of the main person in this image and give a tight box around it: from the top \
            of the forehead to the bottom of the chin, and from ear to ear. Do not include the hair, neck \
            or shoulders.
            The image is 1000 by 1000 pixels. Answer with JSON only, no other text: \
            {"bbox_2d": [x1, y1, x2, y2]}, in pixels from the top-left corner.
            If there is no face in the image, answer {"bbox_2d": null}.""";

    private static final TypeReference<List<VisionBox>> VISION_BOXES = new TypeReference<>() {
    };

    private final OpenAiChatModel visionChatModel;
    private final JsonMapper jsonMapper;
    private final UserLlmKeyService userLlmKeyService;

    public AvatarFramingService(@Qualifier(VISION_CHAT_MODEL) OpenAiChatModel visionChatModel,
                                JsonMapper jsonMapper,
                                UserLlmKeyService userLlmKeyService) {
        this.visionChatModel = visionChatModel;
        this.jsonMapper = jsonMapper;
        this.userLlmKeyService = userLlmKeyService;
    }

    /**
     * @throws AvatarRejectedException 400/413/415 for an unusable image, 422 when no person is found,
     *                                 502 when the vision model cannot be reached
     * @throws com.solesonic.exception.llm.LlmKeyMissingException when the user has no model key
     */
    public AvatarFraming frame(UUID userId, String dataUri) {
        UserAvatarService.ValidatedImage validatedImage = UserAvatarService.validateImage(dataUri, MAX_DECODED_BYTES);
        LlmApiKey llmApiKey = userLlmKeyService.requireKey(userId);

        Media media = Media.builder()
                .mimeType(MimeType.valueOf(validatedImage.mimeType()))
                .data(validatedImage.bytes())
                .build();

        UserMessage userMessage = UserMessage.builder()
                .text(INSTRUCTION)
                .media(List.of(media))
                .build();

        String answer;

        try {
            ChatResponse chatResponse = LlmCredentialScope.asUser(llmApiKey, () -> visionChatModel.call(new Prompt(userMessage)));
            answer = chatResponse.getResult() == null ? null : chatResponse.getResult().getOutput().getText();
        } catch (RuntimeException runtimeException) {
            log.warn("The vision model could not frame an avatar photo for user {}: {} (root cause: {})", userId,
                    runtimeException.getMessage(), ExceptionUtils.getRootCauseMessage(runtimeException));

            throw new AvatarRejectedException(BAD_GATEWAY, "The vision model is unavailable right now. Try again shortly.");
        }

        log.info("The vision model located the avatar face for user {}: {}", userId, StringUtils.abbreviate(answer, 200));

        return parse(answer).orElseThrow(() -> new AvatarRejectedException(UNPROCESSABLE_ENTITY,
                "No face was found in that photo."));
    }

    /**
     * Reads the model's box. It is asked for one object in 0–1000 pixels, but a list of objects,
     * a code fence around the JSON, or fractions from 0 to 1 are accepted too.
     */
    Optional<AvatarFraming> parse(String answer) {
        String json = jsonPart(answer);

        if (json == null) {
            return Optional.empty();
        }

        List<Double> box;

        try {
            box = json.startsWith("[")
                    ? jsonMapper.readValue(json, VISION_BOXES).stream()
                    .filter(Objects::nonNull)
                    .map(VisionBox::bbox2d)
                    .filter(Objects::nonNull)
                    .findFirst()
                    .orElse(null)
                    : jsonMapper.readValue(json, VisionBox.class).bbox2d();
        } catch (JacksonException jacksonException) {
            log.debug("The vision model's framing answer is not the JSON asked for: {}", jacksonException.getMessage());

            return Optional.empty();
        }

        return toFraming(box);
    }

    static Optional<AvatarFraming> toFraming(List<Double> box) {
        if (box == null || box.size() != 4 || box.stream().anyMatch(Objects::isNull)) {
            return Optional.empty();
        }

        double scale = box.stream().allMatch(value -> value <= 1.0) ? 1.0 : RELATIVE_SCALE;

        double left = clamp(Math.min(box.get(0), box.get(2)) / scale);
        double right = clamp(Math.max(box.get(0), box.get(2)) / scale);
        double top = clamp(Math.min(box.get(1), box.get(3)) / scale);
        double bottom = clamp(Math.max(box.get(1), box.get(3)) / scale);

        if (right - left < MIN_BOX_FRACTION || bottom - top < MIN_BOX_FRACTION) {
            return Optional.empty();
        }

        return Optional.of(new AvatarFraming(left, top, right - left, bottom - top));
    }

    private static double clamp(double value) {
        return Math.clamp(value, 0.0, 1.0);
    }

    private static String jsonPart(String answer) {
        if (StringUtils.isBlank(answer)) {
            return null;
        }

        int objectStart = answer.indexOf('{');
        int arrayStart = answer.indexOf('[');
        int start = objectStart < 0 ? arrayStart : arrayStart < 0 ? objectStart : Math.min(objectStart, arrayStart);

        if (start < 0) {
            return null;
        }

        char closing = answer.charAt(start) == '[' ? ']' : '}';
        int end = answer.lastIndexOf(closing);

        return end > start ? answer.substring(start, end + 1) : null;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record VisionBox(@JsonProperty("bbox_2d") List<Double> bbox2d) {
    }
}
