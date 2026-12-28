package com.solesonic.service.video;

import com.solesonic.model.user.UserFilter;
import com.solesonic.model.video.GeneratedVideo;
import com.solesonic.model.video.GeneratedVideoSummary;
import com.solesonic.model.video.VideoStatus;
import com.solesonic.repository.video.GeneratedVideoRepository;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.user.UserProfileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GeneratedVideoServiceTest {

    private static final UUID OWNER_ID = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID OTHER_ID = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
    private static final UUID VIDEO_ID = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final Pageable FIRST_PAGE = PageRequest.of(0, 20);

    @Mock
    private GeneratedVideoRepository generatedVideoRepository;
    @Mock
    private UserRequestContext userRequestContext;
    @Mock
    private UserProfileService userProfileService;
    @Mock
    private VideoServiceDetailsClient videoServiceDetailsClient;

    @TempDir
    private Path storageDirectory;

    private GeneratedVideoService generatedVideoService;

    @BeforeEach
    void setUp() {
        generatedVideoService = new GeneratedVideoService(generatedVideoRepository, userRequestContext,
                userProfileService, videoServiceDetailsClient, storageDirectory, "");
    }

    @Test
    void listsEveryUsersVideosNamingTheirOwners() {
        GeneratedVideo generatedVideo = video(OWNER_ID);
        when(userProfileService.filter(null, null)).thenReturn(UserFilter.EVERYONE);
        when(generatedVideoRepository.findAllByOrderByCreatedDesc(FIRST_PAGE)).thenReturn(new PageImpl<>(List.of(generatedVideo)));
        when(userProfileService.usernames(List.of(OWNER_ID))).thenReturn(Map.of(OWNER_ID, "ada"));

        Page<GeneratedVideoSummary> summaries = generatedVideoService.listAll(null, null, FIRST_PAGE);

        assertThat(summaries.getContent()).singleElement()
                .satisfies(summary -> assertThat(summary.username()).isEqualTo("ada"));
    }

    @Test
    void narrowsTheAdminListingToOneUser() {
        when(userProfileService.filter(OWNER_ID, null)).thenReturn(UserFilter.of(OWNER_ID));
        when(generatedVideoRepository.findByUserIdOrderByCreatedDesc(OWNER_ID, FIRST_PAGE))
                .thenReturn(new PageImpl<>(List.of(video(OWNER_ID))));

        assertThat(generatedVideoService.listAll(OWNER_ID, null, FIRST_PAGE).getContent()).hasSize(1);
        verify(generatedVideoRepository, never()).findAllByOrderByCreatedDesc(any());
    }

    @Test
    void returnsNothingWhenTheUsernameMatchesNobody() {
        when(userProfileService.filter(null, "nobody")).thenReturn(UserFilter.NOBODY);

        assertThat(generatedVideoService.listAll(null, "nobody", FIRST_PAGE).getContent()).isEmpty();
    }

    @Test
    void thePolledStatusOfARenderingVideoCarriesTheLiveProgress() {
        GeneratedVideo generatedVideo = video(OWNER_ID);
        generatedVideo.setStatus(VideoStatus.IN_PROGRESS);
        generatedVideo.setProgress(25);
        generatedVideo.setProviderVideoId("video_provider");
        when(userRequestContext.getUserId()).thenReturn(OWNER_ID);
        when(generatedVideoRepository.findByIdAndUserId(VIDEO_ID, OWNER_ID)).thenReturn(Optional.of(generatedVideo));
        when(videoServiceDetailsClient.progress("video_provider"))
                .thenReturn(Optional.of(new VideoServiceDetailsClient.LiveProgress(41, "Segment 2 of 4: Rendering, step 3 of 20")));

        GeneratedVideoSummary summary = generatedVideoService.metadata(VIDEO_ID);

        assertThat(summary.progress()).isEqualTo(41);
        assertThat(summary.progressMessage()).isEqualTo("Segment 2 of 4: Rendering, step 3 of 20");
    }

    @Test
    void theLiveProgressNeverGoesBackwards() {
        GeneratedVideo generatedVideo = video(OWNER_ID);
        generatedVideo.setStatus(VideoStatus.IN_PROGRESS);
        generatedVideo.setProgress(50);
        generatedVideo.setProviderVideoId("video_provider");
        when(userRequestContext.getUserId()).thenReturn(OWNER_ID);
        when(generatedVideoRepository.findByIdAndUserId(VIDEO_ID, OWNER_ID)).thenReturn(Optional.of(generatedVideo));
        when(videoServiceDetailsClient.progress("video_provider"))
                .thenReturn(Optional.of(new VideoServiceDetailsClient.LiveProgress(30, "Rendering")));

        assertThat(generatedVideoService.metadata(VIDEO_ID).progress()).isEqualTo(50);
    }

    @Test
    void thePolledStatusOfAFinishedVideoAsksTheVideoServiceNothing() {
        GeneratedVideo generatedVideo = video(OWNER_ID);
        generatedVideo.setStatus(VideoStatus.COMPLETED);
        generatedVideo.setProviderVideoId("video_provider");
        when(userRequestContext.getUserId()).thenReturn(OWNER_ID);
        when(generatedVideoRepository.findByIdAndUserId(VIDEO_ID, OWNER_ID)).thenReturn(Optional.of(generatedVideo));

        assertThat(generatedVideoService.metadata(VIDEO_ID).progressMessage()).isNull();
        org.mockito.Mockito.verifyNoInteractions(videoServiceDetailsClient);
    }

    @Test
    void renamesTheCallersVideoStrippingWhitespace() {
        GeneratedVideo generatedVideo = video(OWNER_ID);
        when(generatedVideoRepository.findByIdAndUserId(VIDEO_ID, OWNER_ID)).thenReturn(Optional.of(generatedVideo));
        when(generatedVideoRepository.save(generatedVideo)).thenReturn(generatedVideo);

        GeneratedVideoSummary summary = generatedVideoService.renameForUser(VIDEO_ID, OWNER_ID, "  Waving  ");

        assertThat(summary.name()).isEqualTo("Waving");
    }

    @Test
    void refusesToRenameAnotherUsersVideo() {
        when(generatedVideoRepository.findByIdAndUserId(VIDEO_ID, OTHER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> generatedVideoService.renameForUser(VIDEO_ID, OTHER_ID, "Mine now"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void refusesABlankName() {
        when(generatedVideoRepository.findByIdAndUserId(VIDEO_ID, OWNER_ID)).thenReturn(Optional.of(video(OWNER_ID)));

        assertThatThrownBy(() -> generatedVideoService.renameForUser(VIDEO_ID, OWNER_ID, "  "))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        verify(generatedVideoRepository, never()).save(any());
    }

    @Test
    void renamesAnyUsersVideoForAnAdminNamingTheOwner() {
        GeneratedVideo generatedVideo = video(OWNER_ID);
        when(generatedVideoRepository.findById(VIDEO_ID)).thenReturn(Optional.of(generatedVideo));
        when(generatedVideoRepository.save(generatedVideo)).thenReturn(generatedVideo);
        when(userProfileService.usernames(List.of(OWNER_ID))).thenReturn(Map.of(OWNER_ID, "ada"));

        GeneratedVideoSummary summary = generatedVideoService.rename(VIDEO_ID, "Moderated");

        assertThat(summary.name()).isEqualTo("Moderated");
        assertThat(summary.username()).isEqualTo("ada");
    }

    @Test
    void deletesAnyUsersVideoWithItsClip() throws Exception {
        GeneratedVideo generatedVideo = video(OWNER_ID);
        Path clip = Files.write(storageDirectory.resolve(VIDEO_ID + ".mp4"), new byte[]{1});
        when(generatedVideoRepository.findById(VIDEO_ID)).thenReturn(Optional.of(generatedVideo));

        generatedVideoService.delete(VIDEO_ID);

        verify(generatedVideoRepository).deleteAll(List.of(generatedVideo));
        assertThat(clip).doesNotExist();
    }

    @Test
    void servesAnyUsersFinishedClipToAnAdmin() throws Exception {
        GeneratedVideo generatedVideo = video(OTHER_ID);
        generatedVideo.setStatus(VideoStatus.COMPLETED);
        Path clip = Files.write(storageDirectory.resolve(VIDEO_ID + ".mp4"), new byte[]{1});
        when(generatedVideoRepository.findById(VIDEO_ID)).thenReturn(Optional.of(generatedVideo));

        assertThat(generatedVideoService.contentAny(VIDEO_ID)).isEqualTo(clip);
    }

    @Test
    void summarizesAFinishedVideoWithItsTypesAndThumbnailUrl() {
        GeneratedVideo generatedVideo = video(OWNER_ID);
        generatedVideo.setStatus(VideoStatus.COMPLETED);
        generatedVideo.setContentType("video/mp4");
        generatedVideo.setThumbnailContentType("image/jpeg");

        GeneratedVideoSummary summary = generatedVideoService.summary(generatedVideo);

        assertThat(summary.contentType()).isEqualTo("video/mp4");
        assertThat(summary.thumbnailUrl()).isEqualTo("/videos/" + VIDEO_ID + "/thumbnail");
        assertThat(summary.thumbnailContentType()).isEqualTo("image/jpeg");
    }

    @Test
    void offersNoThumbnailUntilTheVideoIsDone() {
        assertThat(generatedVideoService.summary(video(OWNER_ID)).thumbnailUrl()).isNull();
    }

    @Test
    void deletesTheThumbnailWithTheVideo() throws Exception {
        GeneratedVideo generatedVideo = video(OWNER_ID);
        Path thumbnail = Files.write(storageDirectory.resolve(VIDEO_ID + ".thumbnail"), new byte[]{1});
        when(generatedVideoRepository.findById(VIDEO_ID)).thenReturn(Optional.of(generatedVideo));

        generatedVideoService.delete(VIDEO_ID);

        assertThat(thumbnail).doesNotExist();
    }

    private static GeneratedVideo video(UUID ownerId) {
        GeneratedVideo generatedVideo = new GeneratedVideo();
        generatedVideo.setId(VIDEO_ID);
        generatedVideo.setUserId(ownerId);
        generatedVideo.setPrompt("she waves");
        generatedVideo.setStatus(VideoStatus.QUEUED);
        return generatedVideo;
    }
}
