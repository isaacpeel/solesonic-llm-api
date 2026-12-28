package com.solesonic.api.media;

import com.solesonic.model.image.GeneratedImage;
import com.solesonic.model.media.MediaKind;
import com.solesonic.model.media.MediaShareRequest;
import com.solesonic.model.media.MediaShareSummary;
import com.solesonic.model.video.GeneratedVideo;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.media.MediaShareService;
import com.solesonic.service.video.GeneratedVideoService;
import com.solesonic.service.video.VideoThumbnailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class MediaShareControllerTest {

    private static final UUID USER_ID = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID IMAGE_ID = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID VIDEO_ID = UUID.fromString("00000000-0000-0000-0000-0000000000b2");
    private static final UUID SHARE_ID = UUID.fromString("00000000-0000-0000-0000-0000000000c1");

    @Mock
    private MediaShareService mediaShareService;
    @Mock
    private GeneratedVideoService generatedVideoService;
    @Mock
    private VideoThumbnailService videoThumbnailService;
    @Mock
    private UserRequestContext userRequestContext;

    @TempDir
    private Path tempDir;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        lenient().when(userRequestContext.getUserId()).thenReturn(USER_ID);

        mockMvc = MockMvcBuilders
                .standaloneSetup(new MediaShareController(mediaShareService, generatedVideoService, videoThumbnailService, userRequestContext))
                .build();
    }

    @Test
    void createsAShare() throws Exception {
        MediaShareRequest request = new MediaShareRequest(MediaKind.IMAGE, IMAGE_ID, "bob");
        when(mediaShareService.share(USER_ID, request)).thenReturn(new MediaShareService.ShareResult(summary(), true));

        mockMvc.perform(post("/media/shares").contentType(MediaType.APPLICATION_JSON).content("""
                        {"kind": "IMAGE", "mediaId": "%s", "username": "bob"}""".formatted(IMAGE_ID)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.shareId").value(SHARE_ID.toString()))
                .andExpect(jsonPath("$.recipientUsername").value("bob"));
    }

    @Test
    void answersOkWithTheExistingShare() throws Exception {
        MediaShareRequest request = new MediaShareRequest(MediaKind.IMAGE, IMAGE_ID, "bob");
        when(mediaShareService.share(USER_ID, request)).thenReturn(new MediaShareService.ShareResult(summary(), false));

        mockMvc.perform(post("/media/shares").contentType(MediaType.APPLICATION_JSON).content("""
                        {"kind": "IMAGE", "mediaId": "%s", "username": "bob"}""".formatted(IMAGE_ID)))
                .andExpect(status().isOk());
    }

    @Test
    void listsAnItemsShares() throws Exception {
        when(mediaShareService.forMedia(USER_ID, MediaKind.IMAGE, IMAGE_ID)).thenReturn(List.of(summary()));

        mockMvc.perform(get("/media/shares").param("kind", "IMAGE").param("mediaId", IMAGE_ID.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].shareId").value(SHARE_ID.toString()));
    }

    @Test
    void servesASharedImageWithoutLongCaching() throws Exception {
        GeneratedImage generatedImage = new GeneratedImage();
        generatedImage.setContentType("image/png");
        generatedImage.setSha256("abc");
        generatedImage.setImageData(new byte[]{1, 2, 3});
        when(mediaShareService.kind(SHARE_ID, USER_ID)).thenReturn(MediaKind.IMAGE);
        when(mediaShareService.image(SHARE_ID, USER_ID)).thenReturn(generatedImage);

        mockMvc.perform(get("/media/shares/{shareId}/content", SHARE_ID))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/png"))
                .andExpect(content().bytes(new byte[]{1, 2, 3}))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache, private"));
    }

    @Test
    void servesASharedVideo() throws Exception {
        Path clip = Files.write(tempDir.resolve("clip.mp4"), new byte[]{9, 9});
        GeneratedVideo generatedVideo = new GeneratedVideo();
        generatedVideo.setContentType("video/mp4");
        generatedVideo.setSha256("def");
        when(mediaShareService.kind(SHARE_ID, USER_ID)).thenReturn(MediaKind.VIDEO);
        when(mediaShareService.videoId(SHARE_ID, USER_ID)).thenReturn(VIDEO_ID);
        when(generatedVideoService.contentAny(VIDEO_ID)).thenReturn(clip);
        when(generatedVideoService.getAny(VIDEO_ID)).thenReturn(generatedVideo);

        mockMvc.perform(get("/media/shares/{shareId}/content", SHARE_ID))
                .andExpect(status().isOk())
                .andExpect(content().contentType("video/mp4"))
                .andExpect(content().bytes(new byte[]{9, 9}));
    }

    @Test
    void someoneElsesShareIsNotFound() throws Exception {
        when(mediaShareService.kind(SHARE_ID, USER_ID))
                .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Shared media not found"));

        mockMvc.perform(get("/media/shares/{shareId}/content", SHARE_ID))
                .andExpect(status().isNotFound());
    }

    @Test
    void revokesAShare() throws Exception {
        mockMvc.perform(delete("/media/shares/{shareId}", SHARE_ID))
                .andExpect(status().isNoContent());

        verify(mediaShareService).revoke(SHARE_ID, USER_ID);
    }

    private static MediaShareSummary summary() {
        return new MediaShareSummary(SHARE_ID, MediaKind.IMAGE, IMAGE_ID, "ada", "bob", true, "Sunset", "image/png",
                1024, 1024, null, null, 4L, ZonedDateTime.parse("2026-12-08T10:00:00Z"),
                ZonedDateTime.parse("2026-12-08T10:00:00Z"), "/izzybot/media/shares/" + SHARE_ID + "/content", null);
    }
}
