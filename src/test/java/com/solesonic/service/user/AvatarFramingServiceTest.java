package com.solesonic.service.user;

import com.solesonic.exception.llm.LlmKeyMissingException;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.user.AvatarFraming;
import com.solesonic.service.llm.LlmCredentialScope;
import com.solesonic.service.llm.UserLlmKeyService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AvatarFramingServiceTest {

    private static final String JPEG = "data:image/jpeg;base64,"
            + Base64.getEncoder().encodeToString(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2});

    private static final UUID USER_ID = UUID.randomUUID();
    private static final LlmApiKey USER_KEY = new LlmApiKey("sk-user-0000000001");

    @Mock
    private OpenAiChatModel visionChatModel;

    @Mock
    private UserLlmKeyService userLlmKeyService;

    private AvatarFramingService service() {
        return new AvatarFramingService(visionChatModel, JsonMapper.builder().build(), userLlmKeyService);
    }

    private void visionAnswers(String answer) {
        when(userLlmKeyService.requireKey(USER_ID)).thenReturn(USER_KEY);
        when(visionChatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(answer)))));
    }

    @Test
    void returnsTheHeadAndShouldersBoxAsFractions() {
        visionAnswers("{\"bbox_2d\": [500, 100, 900, 700]}");

        AvatarFraming avatarFraming = service().frame(USER_ID, JPEG);

        assertThat(avatarFraming.x()).isCloseTo(0.5, within(1e-9));
        assertThat(avatarFraming.y()).isCloseTo(0.1, within(1e-9));
        assertThat(avatarFraming.width()).isCloseTo(0.4, within(1e-9));
        assertThat(avatarFraming.height()).isCloseTo(0.6, within(1e-9));
    }

    @Test
    void callsTheVisionModelOnTheUsersOwnKey() {
        AtomicReference<Optional<LlmApiKey>> keyInScope = new AtomicReference<>();
        when(userLlmKeyService.requireKey(USER_ID)).thenReturn(USER_KEY);
        when(visionChatModel.call(any(Prompt.class))).thenAnswer(_ -> {
            keyInScope.set(LlmCredentialScope.userKey());
            return new ChatResponse(List.of(new Generation(new AssistantMessage("{\"bbox_2d\": [500, 100, 900, 700]}"))));
        });

        service().frame(USER_ID, JPEG);

        assertThat(keyInScope.get()).contains(USER_KEY);
    }

    @Test
    void refusesAUserWithNoModelKeyWithoutCallingTheModel() {
        when(userLlmKeyService.requireKey(USER_ID)).thenThrow(new LlmKeyMissingException());

        assertThatThrownBy(() -> service().frame(USER_ID, JPEG)).isInstanceOf(LlmKeyMissingException.class);

        verify(visionChatModel, never()).call(any(Prompt.class));
    }

    @Test
    void sendsTheImageWithTheInstruction() {
        visionAnswers("{\"bbox_2d\": [500, 100, 900, 700]}");

        service().frame(USER_ID, JPEG);

        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(visionChatModel).call(prompt.capture());
        UserMessage userMessage = (UserMessage) prompt.getValue().getInstructions().getFirst();
        assertThat(userMessage.getText()).isEqualTo(AvatarFramingService.INSTRUCTION);
        assertThat(userMessage.getMedia()).hasSize(1);
        assertThat(userMessage.getMedia().getFirst().getMimeType().toString()).isEqualTo("image/jpeg");
    }

    @Test
    void acceptsACodeFenceAndAListOfObjects() {
        assertThat(service().parse("```json\n[{\"bbox_2d\": [100, 200, 300, 400], \"label\": \"person\"}]\n```"))
                .hasValueSatisfying(framing -> {
                    assertThat(framing.x()).isCloseTo(0.1, within(1e-9));
                    assertThat(framing.y()).isCloseTo(0.2, within(1e-9));
                    assertThat(framing.width()).isCloseTo(0.2, within(1e-9));
                    assertThat(framing.height()).isCloseTo(0.2, within(1e-9));
                });
    }

    @Test
    void acceptsFractionsAndSwappedCorners() {
        assertThat(service().parse("{\"bbox_2d\": [0.8, 0.6, 0.2, 0.1]}"))
                .hasValueSatisfying(framing -> {
                    assertThat(framing.x()).isCloseTo(0.2, within(1e-9));
                    assertThat(framing.y()).isCloseTo(0.1, within(1e-9));
                    assertThat(framing.width()).isCloseTo(0.6, within(1e-9));
                    assertThat(framing.height()).isCloseTo(0.5, within(1e-9));
                });
    }

    @Test
    void clampsABoxThatRunsOffTheImage() {
        assertThat(service().parse("{\"bbox_2d\": [-50, 0, 1100, 1000]}"))
                .contains(new AvatarFraming(0.0, 0.0, 1.0, 1.0));
    }

    @Test
    void rejectsAnswersWithNoUsableBox() {
        AvatarFramingService service = service();

        assertThat(service.parse("{\"bbox_2d\": null}")).isEmpty();
        assertThat(service.parse("There is no person in this image.")).isEmpty();
        assertThat(service.parse("{\"bbox_2d\": [1, 2, 3]}")).isEmpty();
        assertThat(service.parse("{\"bbox_2d\": [500, 500, 505, 900]}")).isEmpty();
        assertThat(service.parse("{\"bbox_2d\": \"left side\"}")).isEmpty();
        assertThat(service.parse(null)).isEmpty();
    }

    @Test
    void answers422WhenNoPersonIsFound() {
        visionAnswers("{\"bbox_2d\": null}");

        assertThatThrownBy(() -> service().frame(USER_ID, JPEG))
                .isInstanceOfSatisfying(AvatarRejectedException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));
    }

    @Test
    void answers502WhenTheVisionModelFails() {
        when(userLlmKeyService.requireKey(USER_ID)).thenReturn(USER_KEY);
        when(visionChatModel.call(any(Prompt.class))).thenThrow(new IllegalStateException("connection refused"));

        assertThatThrownBy(() -> service().frame(USER_ID, JPEG))
                .isInstanceOfSatisfying(AvatarRejectedException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY));
    }

    @Test
    void rejectsAnUnsupportedImageWithoutCallingTheModel() {
        assertThatThrownBy(() -> service().frame(USER_ID, "data:image/svg+xml;base64,PHN2Zz48L3N2Zz4="))
                .isInstanceOfSatisfying(AvatarRejectedException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE));

        verify(visionChatModel, never()).call(any(Prompt.class));
    }
}
