package com.solesonic.service.speech;

import com.solesonic.exception.speech.SpeechException;
import com.solesonic.service.llm.UserLlmKeyService;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.UUID;

import static com.solesonic.model.speech.SpeechErrorCode.INVALID_TEXT;

/** Speaks a short text on the listener's own model key. */
@Service
public class SpeechService {
    private final LiteLlmSpeechClient liteLlmSpeechClient;
    private final UserLlmKeyService userLlmKeyService;
    private final int maxCharacters;

    public SpeechService(LiteLlmSpeechClient liteLlmSpeechClient,
                         UserLlmKeyService userLlmKeyService,
                         @Value("${solesonic.llm.speech.max-characters}") int maxCharacters) {
        this.liteLlmSpeechClient = liteLlmSpeechClient;
        this.userLlmKeyService = userLlmKeyService;
        this.maxCharacters = maxCharacters;
    }

    public byte[] speak(String text, UUID userId) {
        String trimmedText = StringUtils.strip(text);

        if (StringUtils.isEmpty(trimmedText) || trimmedText.length() > maxCharacters) {
            throw new SpeechException(INVALID_TEXT);
        }

        return liteLlmSpeechClient.speak(trimmedText, userLlmKeyService.requireKey(userId));
    }
}
