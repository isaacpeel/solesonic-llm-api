package com.solesonic.service.video;

import com.solesonic.model.video.GeneratedVideo;
import com.solesonic.model.video.VideoStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VideoThumbnailServiceTest {

    private static final UUID VIDEO_ID = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID OWNER_ID = UUID.fromString("00000000-0000-0000-0000-0000000000a1");

    @Mock
    private GeneratedVideoService generatedVideoService;
    @Mock
    private VideoServiceDetailsClient videoServiceDetailsClient;

    @TempDir
    private Path tempDir;

    private Path thumbnailPath;
    private VideoThumbnailService videoThumbnailService;

    @BeforeEach
    void setUp() {
        thumbnailPath = tempDir.resolve(VIDEO_ID + ".thumbnail");
        videoThumbnailService = new VideoThumbnailService(generatedVideoService, videoServiceDetailsClient);
    }

    @Test
    void servesAStoredThumbnailWithoutFetchingIt() throws Exception {
        Files.write(thumbnailPath, new byte[]{1});
        when(generatedVideoService.get(VIDEO_ID)).thenReturn(video(VideoStatus.COMPLETED, "image/jpeg"));
        when(generatedVideoService.thumbnailPath(VIDEO_ID)).thenReturn(thumbnailPath);

        VideoThumbnailService.Thumbnail thumbnail = videoThumbnailService.thumbnail(VIDEO_ID);

        assertThat(thumbnail).isEqualTo(new VideoThumbnailService.Thumbnail(thumbnailPath, "image/jpeg", "abc123"));
        verifyNoInteractions(videoServiceDetailsClient);
    }

    @Test
    void fetchesAMissingThumbnailFromTheVideoServiceAndRecordsItsType() {
        when(generatedVideoService.getAny(VIDEO_ID)).thenReturn(video(VideoStatus.COMPLETED, null));
        when(generatedVideoService.thumbnailPath(VIDEO_ID)).thenReturn(thumbnailPath);
        doAnswer(invocation -> {
            Files.write(invocation.getArgument(1), new byte[]{(byte) 0xFF, (byte) 0xD8});
            return Optional.of("image/jpeg");
        }).when(videoServiceDetailsClient).downloadThumbnailTo("video_provider", thumbnailPath);

        VideoThumbnailService.Thumbnail thumbnail = videoThumbnailService.thumbnailAny(VIDEO_ID);

        assertThat(thumbnail.contentType()).isEqualTo("image/jpeg");
        assertThat(thumbnailPath).isNotEmptyFile();
        verify(generatedVideoService).recordThumbnail(VIDEO_ID, "image/jpeg");
    }

    @Test
    void fetchesAgainWhenWhatWasStoredIsNotAnImage() throws Exception {
        Files.write(thumbnailPath, new byte[]{0, 0, 0, 0x18});
        when(generatedVideoService.get(VIDEO_ID)).thenReturn(video(VideoStatus.COMPLETED, "video/mp4"));
        when(generatedVideoService.thumbnailPath(VIDEO_ID)).thenReturn(thumbnailPath);
        when(videoServiceDetailsClient.downloadThumbnailTo("video_provider", thumbnailPath)).thenReturn(Optional.of("image/jpeg"));

        assertThat(videoThumbnailService.thumbnail(VIDEO_ID).contentType()).isEqualTo("image/jpeg");
        verify(generatedVideoService).recordThumbnail(VIDEO_ID, "image/jpeg");
    }

    @Test
    void refusesAThumbnailBeforeTheVideoIsDone() {
        when(generatedVideoService.get(VIDEO_ID)).thenReturn(video(VideoStatus.IN_PROGRESS, null));

        assertThatThrownBy(() -> videoThumbnailService.thumbnail(VIDEO_ID))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        verifyNoInteractions(videoServiceDetailsClient);
    }

    @Test
    void answersNotFoundWhenTheVideoServiceHasNone() {
        when(generatedVideoService.get(VIDEO_ID)).thenReturn(video(VideoStatus.COMPLETED, null));
        when(generatedVideoService.thumbnailPath(VIDEO_ID)).thenReturn(thumbnailPath);
        when(videoServiceDetailsClient.downloadThumbnailTo(any(), any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> videoThumbnailService.thumbnail(VIDEO_ID))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(generatedVideoService, never()).recordThumbnail(any(), any());
    }

    private static GeneratedVideo video(VideoStatus status, String thumbnailContentType) {
        GeneratedVideo generatedVideo = new GeneratedVideo();
        generatedVideo.setId(VIDEO_ID);
        generatedVideo.setUserId(OWNER_ID);
        generatedVideo.setProviderVideoId("video_provider");
        generatedVideo.setStatus(status);
        generatedVideo.setSha256("abc123");
        generatedVideo.setThumbnailContentType(thumbnailContentType);
        return generatedVideo;
    }
}
