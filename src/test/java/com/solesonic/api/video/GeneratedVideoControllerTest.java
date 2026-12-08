package com.solesonic.api.video;

import com.solesonic.exception.handler.LlmKeyExceptionHandler;
import com.solesonic.exception.handler.VideoGenerationExceptionHandler;
import com.solesonic.exception.video.VideoGenerationException;
import com.solesonic.model.video.GeneratedVideo;
import com.solesonic.model.video.GeneratedVideoSummary;
import com.solesonic.model.video.VideoGenerationErrorCode;
import com.solesonic.model.video.VideoStatus;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.chat.events.NotificationService;
import com.solesonic.service.video.GeneratedVideoService;
import com.solesonic.service.video.VideoGenerationService;
import com.solesonic.service.video.VideoThumbnailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableHandlerMethodArgumentResolver;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class GeneratedVideoControllerTest {

    private static final UUID USER_ID = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID CHAT_ID = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final UUID VIDEO_ID = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID IMAGE_ID = UUID.fromString("00000000-0000-0000-0000-0000000000e1");

    @Mock
    private VideoGenerationService videoGenerationService;
    @Mock
    private GeneratedVideoService generatedVideoService;
    @Mock
    private NotificationService notificationService;
    @Mock
    private UserRequestContext userRequestContext;
    @Mock
    private VideoThumbnailService videoThumbnailService;

    @TempDir
    private Path tempDir;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        lenient().when(userRequestContext.getUserId()).thenReturn(USER_ID);

        mockMvc = MockMvcBuilders
                .standaloneSetup(new GeneratedVideoController(videoGenerationService, generatedVideoService,
                        notificationService, userRequestContext, videoThumbnailService))
                .setControllerAdvice(new VideoGenerationExceptionHandler(), new LlmKeyExceptionHandler())
                .setCustomArgumentResolvers(new PageableHandlerMethodArgumentResolver())
                .build();
    }

    @Test
    void startsAVideoFromAGeneratedImageAndAnnouncesItInTheChat() throws Exception {
        GeneratedVideoSummary summary = summary(VideoStatus.QUEUED, CHAT_ID);
        when(videoGenerationService.start("she waves", 8, IMAGE_ID, USER_ID, CHAT_ID, null)).thenReturn(summary);

        mockMvc.perform(post("/videos").contentType(MediaType.APPLICATION_JSON).content("""
                        {"prompt": "she waves", "seconds": 8, "referenceImageId": "%s", "chatId": "%s"}""".formatted(IMAGE_ID, CHAT_ID)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.videoId").value(VIDEO_ID.toString()))
                .andExpect(jsonPath("$.status").value("queued"))
                .andExpect(jsonPath("$.contentUrl").value("/videos/" + VIDEO_ID + "/content"));

        verify(notificationService).emitGeneratedVideo(CHAT_ID, summary);
    }

    @Test
    void doesNotAnnounceAVideoWithoutAChat() throws Exception {
        when(videoGenerationService.start("x", null, null, USER_ID, null, null)).thenReturn(summary(VideoStatus.QUEUED, null));

        mockMvc.perform(post("/videos").contentType(MediaType.APPLICATION_JSON).content("{\"prompt\": \"x\"}"))
                .andExpect(status().isAccepted());

        verifyNoInteractions(notificationService);
    }

    @Test
    void answersARefusalWithItsCodeAndStatus() throws Exception {
        when(videoGenerationService.start(any(), any(), any(), any(), any(), any()))
                .thenThrow(new VideoGenerationException(VideoGenerationErrorCode.RATE_LIMITED));

        mockMvc.perform(post("/videos").contentType(MediaType.APPLICATION_JSON).content("{\"prompt\": \"x\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.errorCode").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.message").value(VideoGenerationErrorCode.RATE_LIMITED.userMessage()));
    }

    @Test
    void reportsStatusWithoutCaching() throws Exception {
        when(generatedVideoService.metadata(VIDEO_ID)).thenReturn(summary(VideoStatus.IN_PROGRESS, CHAT_ID));

        mockMvc.perform(get("/videos/{id}/metadata", VIDEO_ID))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.status").value("in_progress"));
    }

    @Test
    void servesTheClipWithRangeSupport() throws Exception {
        Path clip = Files.write(tempDir.resolve(VIDEO_ID + ".mp4"), new byte[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 9});
        GeneratedVideo generatedVideo = new GeneratedVideo();
        generatedVideo.setSha256("abc123");
        when(generatedVideoService.content(VIDEO_ID)).thenReturn(clip);
        when(generatedVideoService.get(VIDEO_ID)).thenReturn(generatedVideo);

        mockMvc.perform(get("/videos/{id}/content", VIDEO_ID))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "video/mp4"))
                .andExpect(header().string(HttpHeaders.ETAG, "\"abc123\""))
                .andExpect(content().bytes(new byte[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 9}));

        mockMvc.perform(get("/videos/{id}/content", VIDEO_ID).header(HttpHeaders.RANGE, "bytes=2-4"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes 2-4/10"))
                .andExpect(content().bytes(new byte[]{2, 3, 4}));
    }

    @Test
    void listsTheCallersVideos() throws Exception {
        when(generatedVideoService.list(any(UUID.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(summary(VideoStatus.COMPLETED, CHAT_ID))));

        mockMvc.perform(get("/videos"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].videoId").value(VIDEO_ID.toString()))
                .andExpect(jsonPath("$.content[0].status").value("completed"));
    }

    @Test
    void deletesTheCallersVideo() throws Exception {
        mockMvc.perform(delete("/videos/{id}", VIDEO_ID)).andExpect(status().isNoContent());

        verify(generatedVideoService).deleteForUser(VIDEO_ID, USER_ID);
    }

    @Test
    void servesTheCallersThumbnailWithItsType() throws Exception {
        Path thumbnail = Files.write(tempDir.resolve(VIDEO_ID + ".thumbnail"), new byte[]{(byte) 0xFF, (byte) 0xD8});
        when(videoThumbnailService.thumbnail(VIDEO_ID))
                .thenReturn(new VideoThumbnailService.Thumbnail(thumbnail, "image/jpeg", "abc123"));

        mockMvc.perform(get("/videos/{id}/thumbnail", VIDEO_ID))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/jpeg"))
                .andExpect(header().string(HttpHeaders.ETAG, "\"abc123-thumbnail-image-jpeg\""))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache, private"))
                .andExpect(content().bytes(new byte[]{(byte) 0xFF, (byte) 0xD8}));
    }

    @Test
    void servesAnyUsersThumbnailToAnAdmin() throws Exception {
        Path thumbnail = Files.write(tempDir.resolve(VIDEO_ID + ".thumbnail"), new byte[]{1});
        when(videoThumbnailService.thumbnailAny(VIDEO_ID))
                .thenReturn(new VideoThumbnailService.Thumbnail(thumbnail, "image/jpeg", "abc123"));

        mockMvc.perform(get("/videos/admin/{id}/thumbnail", VIDEO_ID))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/jpeg"));
    }

    @Test
    void renamesTheCallersVideo() throws Exception {
        when(generatedVideoService.renameForUser(VIDEO_ID, USER_ID, "Waving"))
                .thenReturn(summary(VideoStatus.COMPLETED, CHAT_ID));

        mockMvc.perform(patch("/videos/{id}", VIDEO_ID).contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"Waving\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.videoId").value(VIDEO_ID.toString()));

        verify(generatedVideoService).renameForUser(VIDEO_ID, USER_ID, "Waving");
    }

    @Test
    void listsEveryUsersVideosForAnAdminFilteredByUser() throws Exception {
        when(generatedVideoService.listAll(eq(USER_ID), isNull(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(summary(VideoStatus.COMPLETED, CHAT_ID).withUsername("ada"))));

        mockMvc.perform(get("/videos/admin").param("userId", USER_ID.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].videoId").value(VIDEO_ID.toString()))
                .andExpect(jsonPath("$.content[0].username").value("ada"));
    }

    @Test
    void servesAnyUsersClipToAnAdmin() throws Exception {
        Path clip = Files.write(tempDir.resolve(VIDEO_ID + ".mp4"), new byte[]{1, 2, 3});
        GeneratedVideo generatedVideo = new GeneratedVideo();
        generatedVideo.setSha256("def456");
        when(generatedVideoService.contentAny(VIDEO_ID)).thenReturn(clip);
        when(generatedVideoService.getAny(VIDEO_ID)).thenReturn(generatedVideo);

        mockMvc.perform(get("/videos/admin/{id}/content", VIDEO_ID))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, "\"def456\""))
                .andExpect(content().bytes(new byte[]{1, 2, 3}));
    }

    @Test
    void renamesAnyUsersVideoForAnAdmin() throws Exception {
        when(generatedVideoService.rename(VIDEO_ID, "Moderated")).thenReturn(summary(VideoStatus.COMPLETED, CHAT_ID));

        mockMvc.perform(patch("/videos/admin/{id}", VIDEO_ID).contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"Moderated\"}"))
                .andExpect(status().isOk());

        verify(generatedVideoService).rename(VIDEO_ID, "Moderated");
    }

    @Test
    void deletesAnyUsersVideoForAnAdmin() throws Exception {
        mockMvc.perform(delete("/videos/admin/{id}", VIDEO_ID)).andExpect(status().isNoContent());

        verify(generatedVideoService).delete(VIDEO_ID);
    }

    private static GeneratedVideoSummary summary(VideoStatus status, UUID chatId) {
        return new GeneratedVideoSummary(VIDEO_ID, USER_ID, chatId, null, "/videos/" + VIDEO_ID + "/content", "she waves", null,
                "solesonic-video", status, status == VideoStatus.COMPLETED ? 100 : 0, null, null, 8, "1280x720",
                null, null, IMAGE_ID, null, null);
    }
}
