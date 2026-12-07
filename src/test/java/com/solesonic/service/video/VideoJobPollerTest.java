package com.solesonic.service.video;

import com.solesonic.exception.video.VideoGenerationException;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.push.PushEvent;
import com.solesonic.model.video.GeneratedVideo;
import com.solesonic.model.video.GeneratedVideoSummary;
import com.solesonic.model.video.VideoGenerationErrorCode;
import com.solesonic.model.video.VideoStatus;
import com.solesonic.service.chat.events.NotificationService;
import com.solesonic.service.llm.UserLlmKeyService;
import com.solesonic.service.push.PushNotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VideoJobPollerTest {

    private static final UUID USER_ID = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID CHAT_ID = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final LlmApiKey LLM_API_KEY = new LlmApiKey("user-key-0001");
    private static final String SESSION_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

    @Mock
    private GeneratedVideoService generatedVideoService;
    @Mock
    private LiteLlmVideoClient liteLlmVideoClient;
    @Mock
    private UserLlmKeyService userLlmKeyService;
    @Mock
    private NotificationService notificationService;
    @Mock
    private PushNotificationService pushNotificationService;
    @Mock
    private VideoServiceDetailsClient videoServiceDetailsClient;

    @TempDir
    private Path tempDir;

    private VideoJobPoller videoJobPoller;

    @BeforeEach
    void setUp() {
        videoJobPoller = new VideoJobPoller(generatedVideoService, liteLlmVideoClient, userLlmKeyService,
                notificationService, pushNotificationService, videoServiceDetailsClient, Duration.ofMinutes(45), Duration.ofMinutes(1));
        lenient().when(userLlmKeyService.findKey(USER_ID)).thenReturn(Optional.of(LLM_API_KEY));
        lenient().when(generatedVideoService.summary(any())).thenAnswer(invocation -> summary(invocation.getArgument(0)));
    }

    @Test
    void recordsProgressWhileRendering() {
        GeneratedVideo video = video(VideoStatus.QUEUED, 0, ZonedDateTime.now());
        when(liteLlmVideoClient.retrieve("video_abc", LLM_API_KEY, SESSION_ID))
                .thenReturn(new LiteLlmVideoClient.ProviderVideo("video_abc", VideoStatus.IN_PROGRESS, 50, null));

        videoJobPoller.follow(video);

        verify(generatedVideoService).recordProgress(video.getId(), VideoStatus.IN_PROGRESS, 50);
        verifyNoInteractions(notificationService, pushNotificationService);
    }

    @Test
    void writesNothingWhenNothingChanged() {
        GeneratedVideo video = video(VideoStatus.IN_PROGRESS, 50, ZonedDateTime.now());
        when(liteLlmVideoClient.retrieve("video_abc", LLM_API_KEY, SESSION_ID))
                .thenReturn(new LiteLlmVideoClient.ProviderVideo("video_abc", VideoStatus.IN_PROGRESS, 50, null));

        videoJobPoller.follow(video);

        verify(generatedVideoService, never()).recordProgress(any(), any(), anyInt());
    }

    @Test
    void downloadsAFinishedClipThenTellsTheChatAndPushes() throws Exception {
        GeneratedVideo video = video(VideoStatus.IN_PROGRESS, 50, ZonedDateTime.now());
        Path clip = tempDir.resolve("videos").resolve(video.getId() + ".mp4");
        when(generatedVideoService.clipPath(video.getId())).thenReturn(clip);
        when(liteLlmVideoClient.retrieve("video_abc", LLM_API_KEY, SESSION_ID))
                .thenReturn(new LiteLlmVideoClient.ProviderVideo("video_abc", VideoStatus.COMPLETED, 100, null));
        doAnswer(invocation -> Files.write(invocation.getArgument(2, Path.class), new byte[]{1, 2, 3}))
                .when(liteLlmVideoClient).downloadTo(eq("video_abc"), eq(LLM_API_KEY), eq(clip), eq(SESSION_ID));
        GeneratedVideo completed = video(VideoStatus.COMPLETED, 100, video.getCreated());
        completed.setId(video.getId());
        when(videoServiceDetailsClient.revisedPrompt("video_abc")).thenReturn(Optional.of("A fox, rewritten"));
        when(generatedVideoService.complete(eq(video.getId()), eq(3L), anyString(), eq("A fox, rewritten"))).thenReturn(completed);

        videoJobPoller.follow(video);

        assertThat(clip).exists();
        verify(notificationService).emitGeneratedVideo(eq(CHAT_ID), any(GeneratedVideoSummary.class));
        verify(pushNotificationService).push(USER_ID, new PushEvent.VideoReady(CHAT_ID, video.getId()));
    }

    @Test
    void recordsAFailureWithItsCode() {
        GeneratedVideo video = video(VideoStatus.IN_PROGRESS, 0, ZonedDateTime.now());
        when(liteLlmVideoClient.retrieve("video_abc", LLM_API_KEY, SESSION_ID))
                .thenReturn(new LiteLlmVideoClient.ProviderVideo("video_abc", VideoStatus.FAILED, 0, "generation_timeout"));
        when(generatedVideoService.fail(video.getId(), VideoGenerationErrorCode.GENERATION_TIMEOUT)).thenReturn(video);

        videoJobPoller.follow(video);

        verify(generatedVideoService).fail(video.getId(), VideoGenerationErrorCode.GENERATION_TIMEOUT);
        verify(notificationService).emitGeneratedVideo(eq(CHAT_ID), any());
        verifyNoInteractions(pushNotificationService);
    }

    @Test
    void retriesAnUnavailableLookupOnTheNextPass() {
        GeneratedVideo video = video(VideoStatus.IN_PROGRESS, 0, ZonedDateTime.now());
        when(liteLlmVideoClient.retrieve("video_abc", LLM_API_KEY, SESSION_ID))
                .thenThrow(new VideoGenerationException(VideoGenerationErrorCode.BACKEND_UNAVAILABLE));

        videoJobPoller.follow(video);

        verify(generatedVideoService, never()).fail(any(), any());
    }

    @Test
    void timesOutAVideoPastItsDeadline() {
        GeneratedVideo video = video(VideoStatus.IN_PROGRESS, 0, ZonedDateTime.now().minusMinutes(60));
        when(generatedVideoService.fail(video.getId(), VideoGenerationErrorCode.GENERATION_TIMEOUT)).thenReturn(video);

        videoJobPoller.follow(video);

        verify(generatedVideoService).fail(video.getId(), VideoGenerationErrorCode.GENERATION_TIMEOUT);
        verifyNoInteractions(liteLlmVideoClient);
    }

    @Test
    void failsAVideoWhoseOwnerHasNoKey() {
        GeneratedVideo video = video(VideoStatus.QUEUED, 0, ZonedDateTime.now());
        when(userLlmKeyService.findKey(USER_ID)).thenReturn(Optional.empty());
        when(generatedVideoService.fail(video.getId(), VideoGenerationErrorCode.FORBIDDEN)).thenReturn(video);

        videoJobPoller.follow(video);

        verify(generatedVideoService).fail(video.getId(), VideoGenerationErrorCode.FORBIDDEN);
    }

    @Test
    void keepsPollingTheOthersWhenOneFails() {
        GeneratedVideo broken = video(VideoStatus.IN_PROGRESS, 0, ZonedDateTime.now());
        GeneratedVideo fine = video(VideoStatus.QUEUED, 0, ZonedDateTime.now());
        fine.setProviderVideoId("video_def");
        when(generatedVideoService.pending()).thenReturn(List.of(broken, fine));
        when(liteLlmVideoClient.retrieve("video_abc", LLM_API_KEY, SESSION_ID)).thenThrow(new IllegalStateException("boom"));
        when(liteLlmVideoClient.retrieve("video_def", LLM_API_KEY, SESSION_ID))
                .thenReturn(new LiteLlmVideoClient.ProviderVideo("video_def", VideoStatus.IN_PROGRESS, 10, null));

        videoJobPoller.poll();

        verify(generatedVideoService).recordProgress(fine.getId(), VideoStatus.IN_PROGRESS, 10);
    }

    @Test
    void mapsServiceErrorCodes() {
        assertThat(VideoJobPoller.errorCode("generation_timeout")).isEqualTo(VideoGenerationErrorCode.GENERATION_TIMEOUT);
        assertThat(VideoJobPoller.errorCode("comfyui_unavailable")).isEqualTo(VideoGenerationErrorCode.BACKEND_UNAVAILABLE);
        assertThat(VideoJobPoller.errorCode("generation_failed")).isEqualTo(VideoGenerationErrorCode.GENERATION_FAILED);
        assertThat(VideoJobPoller.errorCode(null)).isEqualTo(VideoGenerationErrorCode.GENERATION_FAILED);
    }

    private static GeneratedVideo video(VideoStatus status, int progress, ZonedDateTime created) {
        GeneratedVideo generatedVideo = new GeneratedVideo();
        generatedVideo.setId(UUID.randomUUID());
        generatedVideo.setUserId(USER_ID);
        generatedVideo.setChatId(CHAT_ID);
        generatedVideo.setProviderVideoId("video_abc");
        generatedVideo.setLiteLlmSessionId(SESSION_ID);
        generatedVideo.setStatus(status);
        generatedVideo.setProgress(progress);
        generatedVideo.setSeconds(5);
        generatedVideo.setCreated(created);
        return generatedVideo;
    }

    private static GeneratedVideoSummary summary(GeneratedVideo generatedVideo) {
        return new GeneratedVideoSummary(generatedVideo.getId(), USER_ID, CHAT_ID, null, "/videos/x/content", "p", null,
                "solesonic-video", generatedVideo.getStatus(), generatedVideo.getProgress(), generatedVideo.getErrorCode(), null,
                5, "1280x720", null, null, null, generatedVideo.getCreated(), null);
    }
}
