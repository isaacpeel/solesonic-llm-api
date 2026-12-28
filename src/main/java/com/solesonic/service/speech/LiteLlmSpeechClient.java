package com.solesonic.service.speech;

import com.openai.client.OpenAIClient;
import com.openai.core.http.HttpResponse;
import com.openai.errors.OpenAIException;
import com.openai.errors.OpenAIServiceException;
import com.openai.models.audio.speech.SpeechCreateParams;
import com.solesonic.exception.speech.SpeechException;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.speech.SpeechErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.TimeoutException;

import static com.solesonic.config.openai.SpeechOpenAiConfig.SPEECH_OPENAI_CLIENT;
import static com.solesonic.model.speech.SpeechErrorCode.FORBIDDEN;
import static com.solesonic.model.speech.SpeechErrorCode.RATE_LIMITED;
import static com.solesonic.model.speech.SpeechErrorCode.TIMEOUT;
import static com.solesonic.model.speech.SpeechErrorCode.UNAVAILABLE;

/**
 * Makes one MP3 clip through LiteLLM's speech route, on the user's own key.
 * <p>
 * The clip is always at normal speed: the browser sets the speed as it plays. Failures are logged by
 * status or exception type only, because an upstream message can repeat the text.
 */
@Component
public class LiteLlmSpeechClient {
    private static final Logger log = LoggerFactory.getLogger(LiteLlmSpeechClient.class);

    private static final double NORMAL_SPEED = 1.0;
    private static final int MAX_CAUSE_DEPTH = 10;

    private final OpenAIClient openAiClient;
    private final String model;
    private final String voice;

    public LiteLlmSpeechClient(@Qualifier(SPEECH_OPENAI_CLIENT) OpenAIClient openAiClient,
                               @Value("${solesonic.llm.speech.model}") String model,
                               @Value("${solesonic.llm.speech.voice}") String voice) {
        this.openAiClient = openAiClient;
        this.model = model;
        this.voice = voice;
    }

    public byte[] speak(String text, LlmApiKey llmApiKey) {
        SpeechCreateParams speechCreateParams = SpeechCreateParams.builder()
                .model(model)
                .voice(voice)
                .input(text)
                .responseFormat(SpeechCreateParams.ResponseFormat.MP3)
                .speed(NORMAL_SPEED)
                .putAdditionalHeader(HttpHeaders.AUTHORIZATION, llmApiKey.bearer())
                .build();

        byte[] clip;

        try (HttpResponse httpResponse = openAiClient.audio().speech().create(speechCreateParams)) {
            clip = httpResponse.body().readAllBytes();
        } catch (OpenAIServiceException openAiServiceException) {
            int status = openAiServiceException.statusCode();
            log.warn("Speech of {} characters was refused with status {}", text.length(), status);

            throw new SpeechException(errorCode(status));
        } catch (OpenAIException | IOException exception) {
            log.warn("Speech of {} characters failed: {}", text.length(), exception.getClass().getSimpleName());

            throw new SpeechException(isTimeout(exception) ? TIMEOUT : UNAVAILABLE);
        }

        if (clip.length == 0) {
            log.warn("Speech of {} characters came back empty", text.length());

            throw new SpeechException(UNAVAILABLE);
        }

        return clip;
    }

    private static SpeechErrorCode errorCode(int status) {
        return switch (status) {
            case 401, 403 -> FORBIDDEN;
            case 429 -> RATE_LIMITED;
            case 408, 504 -> TIMEOUT;
            default -> UNAVAILABLE;
        };
    }

    private static boolean isTimeout(Throwable failure) {
        Throwable cause = failure;

        for (int depth = 0; cause != null && depth < MAX_CAUSE_DEPTH; depth++) {
            if (cause instanceof InterruptedIOException || cause instanceof TimeoutException) {
                return true;
            }

            cause = cause.getCause();
        }

        return false;
    }
}
