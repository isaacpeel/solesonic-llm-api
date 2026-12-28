package com.solesonic.service.video;

import com.solesonic.model.image.MediaOrientation;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import com.solesonic.exception.llm.LlmKeyMissingException;
import com.solesonic.exception.video.VideoGenerationException;
import com.solesonic.model.chat.history.Chat;
import com.solesonic.model.chat.attachment.ChatAttachment;
import com.solesonic.model.chat.history.ChatMessage;
import com.solesonic.repository.chat.ChatMessageRepository;
import com.solesonic.repository.chat.ChatRepository;
import com.solesonic.model.image.GeneratedImage;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.video.GeneratedVideo;
import com.solesonic.model.video.GeneratedVideoSummary;
import com.solesonic.model.video.VideoGenerationErrorCode;
import com.solesonic.model.video.VideoStatus;
import com.solesonic.repository.image.GeneratedImageRepository;
import com.solesonic.service.image.ReferenceImageResolver;
import com.solesonic.service.llm.UserLlmKeyService;
import com.solesonic.service.user.UserProfileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.solesonic.model.image.MediaOrientation.LANDSCAPE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VideoGenerationServiceTest {

    private static final UUID USER_ID = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID CHAT_ID = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final LlmApiKey LLM_API_KEY = new LlmApiKey("user-key-0001");
    private static final LiteLlmVideoClient.ProviderVideo ACCEPTED =
            new LiteLlmVideoClient.ProviderVideo("video_abc", VideoStatus.QUEUED, 0, null);

    @Mock
    private LiteLlmVideoClient liteLlmVideoClient;
    @Mock
    private GeneratedVideoService generatedVideoService;
    @Mock
    private GeneratedImageRepository generatedImageRepository;
    @Mock
    private ChatMessageRepository chatMessageRepository;
    @Mock
    private ChatRepository chatRepository;
    @Mock
    private ReferenceImageResolver referenceImageResolver;
    @Mock
    private UserLlmKeyService userLlmKeyService;
    @Mock
    private UserProfileService userProfileService;

    private VideoGenerationService videoGenerationService;

    @BeforeEach
    void setUp() {
        videoGenerationService = new VideoGenerationService(liteLlmVideoClient, generatedVideoService, generatedImageRepository,
                chatMessageRepository, chatRepository, referenceImageResolver, userLlmKeyService, userProfileService, 5, 120, 1, 4);

        lenient().when(userLlmKeyService.requireKey(USER_ID)).thenReturn(LLM_API_KEY);
        lenient().when(userProfileService.username(USER_ID)).thenReturn(Optional.of("jdoe"));
        lenient().when(liteLlmVideoClient.model()).thenReturn("solesonic-video");
        lenient().when(liteLlmVideoClient.create(anyString(), anyInt(), anyString(), any(), any(), anyString(), anyString())).thenReturn(ACCEPTED);
        lenient().when(generatedVideoService.create(any(), any(), any(), anyString(), anyString(), any(), anyInt(), anyString(), any(), any(), anyString()))
                .thenAnswer(invocation -> video(invocation.getArgument(6)));
        lenient().when(generatedVideoService.summary(any())).thenAnswer(invocation -> summary(invocation.getArgument(0)));
    }

    @Test
    void startsAChatVideoWithTheDefaultLengthOnTheUsersKey() {
        when(referenceImageResolver.usableAttachments(USER_ID, List.of())).thenReturn(List.of());

        GeneratedVideoSummary generatedVideoSummary = videoGenerationService.startInChat("  waves on a beach  ", null, LANDSCAPE, List.of(), USER_ID, CHAT_ID);

        ArgumentCaptor<String> sessionId = ArgumentCaptor.forClass(String.class);
        verify(liteLlmVideoClient).create(eq("waves on a beach"), eq(5), eq("1280x720"), isNull(), eq(LLM_API_KEY), eq("jdoe"), sessionId.capture());
        assertThat(sessionId.getValue()).matches("[0-9a-f]{32}");
        verify(generatedVideoService).create(USER_ID, CHAT_ID, null, "waves on a beach", "solesonic-video", ACCEPTED, 5, "1280x720", null, null,
                sessionId.getValue());
        assertThat(generatedVideoSummary.seconds()).isEqualTo(5);
    }

    @Test
    void animatesTheFirstUsableAttachment() {
        UUID attachmentId = UUID.randomUUID();
        ChatAttachment attachment = new ChatAttachment();
        attachment.setId(attachmentId);
        attachment.setContentType("image/jpeg");
        attachment.setFileData(new byte[]{1, 2, 3});
        when(referenceImageResolver.usableAttachments(USER_ID, List.of(attachmentId))).thenReturn(List.of(attachment));

        videoGenerationService.startInChat("bring it to life", 30, LANDSCAPE, List.of(attachmentId), USER_ID, CHAT_ID);

        ArgumentCaptor<LiteLlmVideoClient.FirstFrame> firstFrame = ArgumentCaptor.forClass(LiteLlmVideoClient.FirstFrame.class);
        verify(liteLlmVideoClient).create(eq("bring it to life"), eq(30), eq("1280x720"), firstFrame.capture(), eq(LLM_API_KEY), eq("jdoe"), anyString());
        assertThat(firstFrame.getValue().bytes()).containsExactly(1, 2, 3);
        assertThat(firstFrame.getValue().contentType()).isEqualTo("image/jpeg");
        verify(generatedVideoService).create(any(), any(), any(), anyString(), anyString(), any(), eq(30), anyString(), eq(attachmentId), isNull(), anyString());
    }

    @Test
    void rendersInTheShapeAskedFor() {
        when(referenceImageResolver.usableAttachments(USER_ID, List.of())).thenReturn(List.of());

        videoGenerationService.startInChat("a dancer", 5, MediaOrientation.PORTRAIT, List.of(), USER_ID, CHAT_ID);

        verify(liteLlmVideoClient).create(eq("a dancer"), eq(5), eq("720x1280"), isNull(), any(), anyString(), anyString());
    }

    @Test
    void anAnimatedImageKeepsItsOwnShape() throws IOException {
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(30, 50, BufferedImage.TYPE_INT_RGB), "png", png);
        ChatAttachment attachment = new ChatAttachment();
        attachment.setId(UUID.randomUUID());
        attachment.setContentType("image/png");
        attachment.setFileData(png.toByteArray());
        when(referenceImageResolver.usableAttachments(USER_ID, List.of(attachment.getId()))).thenReturn(List.of(attachment));

        videoGenerationService.startInChat("she waves", 5, LANDSCAPE, List.of(attachment.getId()), USER_ID, CHAT_ID);

        verify(liteLlmVideoClient).create(eq("she waves"), eq(5), eq("720x1280"), any(LiteLlmVideoClient.FirstFrame.class), any(), anyString(), anyString());
    }

    @Test
    void animatesAGeneratedImageTheUserMayRead() {
        UUID imageId = UUID.randomUUID();
        GeneratedImage generatedImage = new GeneratedImage();
        generatedImage.setImageData(new byte[]{9});
        generatedImage.setContentType("image/png");
        when(generatedImageRepository.findReadableByIdAndUserId(imageId, USER_ID)).thenReturn(Optional.of(generatedImage));

        videoGenerationService.start("she waves", 8, imageId, USER_ID, CHAT_ID, null);

        verify(liteLlmVideoClient).create(eq("she waves"), eq(8), anyString(), any(LiteLlmVideoClient.FirstFrame.class), any(), anyString(), anyString());
        verify(generatedVideoService).create(eq(USER_ID), eq(CHAT_ID), isNull(), anyString(), anyString(), any(), eq(8), anyString(), isNull(), eq(imageId), anyString());
    }

    @Test
    void takesTheChatFromTheMessageWhenItIsTheCallersOwn() {
        UUID messageId = UUID.randomUUID();
        ChatMessage chatMessage = new ChatMessage();
        chatMessage.setChatId(CHAT_ID);
        when(chatMessageRepository.findById(messageId)).thenReturn(Optional.of(chatMessage));
        when(chatRepository.findByIdAndUserId(CHAT_ID, USER_ID)).thenReturn(Optional.of(new Chat()));

        videoGenerationService.start("she waves", 5, null, USER_ID, null, messageId);

        verify(generatedVideoService).create(eq(USER_ID), eq(CHAT_ID), eq(messageId), anyString(), anyString(), any(), eq(5), anyString(), isNull(), isNull(), anyString());
    }

    @Test
    void refusesAMessageInSomeoneElsesChat() {
        UUID messageId = UUID.randomUUID();
        ChatMessage chatMessage = new ChatMessage();
        chatMessage.setChatId(CHAT_ID);
        when(chatMessageRepository.findById(messageId)).thenReturn(Optional.of(chatMessage));
        when(chatRepository.findByIdAndUserId(CHAT_ID, USER_ID)).thenReturn(Optional.empty());

        assertCode(() -> videoGenerationService.start("x", 5, null, USER_ID, null, messageId), VideoGenerationErrorCode.INVALID_REFERENCE_IMAGE);
        verifyNoInteractions(liteLlmVideoClient);
    }

    @Test
    void refusesAnImageTheUserMayNotRead() {
        UUID imageId = UUID.randomUUID();
        when(generatedImageRepository.findReadableByIdAndUserId(imageId, USER_ID)).thenReturn(Optional.empty());

        assertCode(() -> videoGenerationService.start("x", 5, imageId, USER_ID, null, null), VideoGenerationErrorCode.INVALID_REFERENCE_IMAGE);
        verifyNoInteractions(liteLlmVideoClient);
    }

    @Test
    void refusesABlankPromptAndALengthOutOfRange() {
        assertCode(() -> videoGenerationService.start("  ", 5, null, USER_ID, null, null), VideoGenerationErrorCode.INVALID_PROMPT);
        assertCode(() -> videoGenerationService.start("x", 0, null, USER_ID, null, null), VideoGenerationErrorCode.INVALID_DURATION);
        assertCode(() -> videoGenerationService.start("x", 121, null, USER_ID, null, null), VideoGenerationErrorCode.INVALID_DURATION);
        verifyNoInteractions(liteLlmVideoClient);
    }

    @Test
    void allowsOneRenderingVideoPerUserAndAFewInTotal() {
        when(generatedVideoService.countPendingForUser(USER_ID)).thenReturn(1L);
        assertCode(() -> videoGenerationService.start("x", 5, null, USER_ID, null, null), VideoGenerationErrorCode.RATE_LIMITED);

        when(generatedVideoService.countPendingForUser(USER_ID)).thenReturn(0L);
        when(generatedVideoService.countPending()).thenReturn(4L);
        assertCode(() -> videoGenerationService.start("x", 5, null, USER_ID, null, null), VideoGenerationErrorCode.RATE_LIMITED);

        verify(liteLlmVideoClient, never()).create(anyString(), anyInt(), anyString(), any(), any(), anyString(), anyString());
    }

    @Test
    void refusesAUserWithoutAModelKey() {
        when(userLlmKeyService.requireKey(USER_ID)).thenThrow(new LlmKeyMissingException());

        assertThatThrownBy(() -> videoGenerationService.start("x", 5, null, USER_ID, null, null)).isInstanceOf(LlmKeyMissingException.class);
        verifyNoInteractions(liteLlmVideoClient);
    }

    @Test
    void estimatesMinutesFromTheLength() {
        assertThat(VideoGenerationService.estimatedMinutes(5)).isEqualTo(8);
        assertThat(VideoGenerationService.estimatedMinutes(60)).isEqualTo(81);
        assertThat(VideoGenerationService.estimatedMinutes(1)).isEqualTo(3);
    }

    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, VideoGenerationErrorCode errorCode) {
        assertThatThrownBy(call).isInstanceOfSatisfying(VideoGenerationException.class,
                exception -> assertThat(exception.getErrorCode()).isEqualTo(errorCode));
    }

    private static GeneratedVideo video(int seconds) {
        GeneratedVideo generatedVideo = new GeneratedVideo();
        generatedVideo.setId(UUID.randomUUID());
        generatedVideo.setSeconds(seconds);
        generatedVideo.setStatus(VideoStatus.QUEUED);
        return generatedVideo;
    }

    private static GeneratedVideoSummary summary(GeneratedVideo generatedVideo) {
        return new GeneratedVideoSummary(generatedVideo.getId(), USER_ID, CHAT_ID, null, "/videos/x/content", "p", null,
                "solesonic-video", generatedVideo.getStatus(), 0, null, null, generatedVideo.getSeconds(), "1280x720",
                null, null, null, null, null);
    }
}
