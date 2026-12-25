package com.solesonic.api.speech;

import com.solesonic.exception.handler.LlmKeyExceptionHandler;
import com.solesonic.exception.handler.SpeechExceptionHandler;
import com.solesonic.exception.llm.LlmKeyMissingException;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.llm.UserLlmKeyService;
import com.solesonic.service.speech.LiteLlmSpeechClient;
import com.solesonic.service.speech.SpeechService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.UUID;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class SpeechControllerTest {

    private static final UUID USER_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final LlmApiKey LLM_API_KEY = new LlmApiKey("user-key-0001");
    private static final byte[] CLIP = {'I', 'D', '3'};
    private static final int MAX_CHARACTERS = 1000;

    @Mock
    private LiteLlmSpeechClient liteLlmSpeechClient;

    @Mock
    private UserLlmKeyService userLlmKeyService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        UserRequestContext userRequestContext = new UserRequestContext();
        userRequestContext.setUserId(USER_ID);

        mockMvc = MockMvcBuilders.standaloneSetup(new SpeechController(
                        new SpeechService(liteLlmSpeechClient, userLlmKeyService, MAX_CHARACTERS), userRequestContext))
                .setControllerAdvice(new SpeechExceptionHandler(), new LlmKeyExceptionHandler())
                .build();
    }

    @Test
    void aTextIsAnsweredWithItsClip() throws Exception {
        when(userLlmKeyService.requireKey(USER_ID)).thenReturn(LLM_API_KEY);
        when(liteLlmSpeechClient.speak("Hello there.", LLM_API_KEY)).thenReturn(CLIP);

        speak("{\"text\":\" Hello there. \"}")
                .andExpect(status().isOk())
                .andExpect(content().contentType("audio/mpeg"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().bytes(CLIP));
    }

    @Test
    void aVoiceOrModelInTheBodyChangesNothing() throws Exception {
        when(userLlmKeyService.requireKey(USER_ID)).thenReturn(LLM_API_KEY);
        when(liteLlmSpeechClient.speak("Hello.", LLM_API_KEY)).thenReturn(CLIP);

        speak("{\"text\":\"Hello.\",\"voice\":\"am_adam\",\"model\":\"large\",\"speed\":3}")
                .andExpect(status().isOk());

        verify(liteLlmSpeechClient).speak("Hello.", LLM_API_KEY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"text\":null}", "{\"text\":\"\"}", "{\"text\":\" \\n \"}"})
    void aBlankTextIsRefused(String body) throws Exception {
        speak(body).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_TEXT"));

        verifyNoInteractions(liteLlmSpeechClient);
    }

    @Test
    void theLongestTextIsAcceptedAndOneMoreCharacterIsNot() throws Exception {
        String longest = "a".repeat(MAX_CHARACTERS);
        when(userLlmKeyService.requireKey(USER_ID)).thenReturn(LLM_API_KEY);
        when(liteLlmSpeechClient.speak(longest, LLM_API_KEY)).thenReturn(CLIP);

        speak("{\"text\":\"" + longest + "\"}").andExpect(status().isOk());
        speak("{\"text\":\"" + longest + "a\"}").andExpect(status().isBadRequest());
    }

    @Test
    void aUserWithoutAKeyIsForbiddenAndNothingIsSent() throws Exception {
        when(userLlmKeyService.requireKey(USER_ID)).thenThrow(new LlmKeyMissingException());

        speak("{\"text\":\"Hello.\"}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("LLM_KEY_MISSING"));

        verifyNoInteractions(liteLlmSpeechClient);
    }

    private ResultActions speak(String body) throws Exception {
        return mockMvc.perform(post("/speech").contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
