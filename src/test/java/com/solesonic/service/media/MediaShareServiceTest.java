package com.solesonic.service.media;

import com.solesonic.model.image.GeneratedImage;
import com.solesonic.model.media.MediaKind;
import com.solesonic.model.media.MediaShare;
import com.solesonic.model.media.MediaShareRequest;
import com.solesonic.model.media.MediaShareSummary;
import com.solesonic.model.video.GeneratedVideo;
import com.solesonic.model.video.VideoStatus;
import com.solesonic.repository.image.GeneratedImageRepository;
import com.solesonic.repository.media.MediaShareRepository;
import com.solesonic.repository.user.UserProfileRepository;
import com.solesonic.repository.video.GeneratedVideoRepository;
import com.solesonic.service.user.UserProfileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MediaShareServiceTest {

    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID RECIPIENT = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
    private static final UUID STRANGER = UUID.fromString("00000000-0000-0000-0000-0000000000a3");
    private static final UUID IMAGE_ID = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID VIDEO_ID = UUID.fromString("00000000-0000-0000-0000-0000000000b2");
    private static final UUID SHARE_ID = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");

    @Mock
    private MediaShareRepository mediaShareRepository;
    @Mock
    private GeneratedImageRepository generatedImageRepository;
    @Mock
    private GeneratedVideoRepository generatedVideoRepository;
    @Mock
    private UserProfileRepository userProfileRepository;
    @Mock
    private UserProfileService userProfileService;

    private MediaShareService mediaShareService;

    @BeforeEach
    void setUp() {
        mediaShareService = new MediaShareService(mediaShareRepository, generatedImageRepository, generatedVideoRepository,
                userProfileRepository, userProfileService, Clock.fixed(NOW, ZoneOffset.UTC), "/izzybot");

        lenient().when(userProfileService.usernames(anyCollection())).thenReturn(Map.of(OWNER, "ada", RECIPIENT, "bob"));
        lenient().when(mediaShareRepository.save(any(MediaShare.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void sharesAnOwnImageWithAnotherUser() {
        when(generatedImageRepository.findByIdAndUserId(IMAGE_ID, OWNER)).thenReturn(Optional.of(image()));
        when(userProfileRepository.findActiveUserIdByUsername("bob")).thenReturn(Optional.of(RECIPIENT));
        when(mediaShareRepository.findByGeneratedImageIdAndRecipientUserId(IMAGE_ID, RECIPIENT)).thenReturn(Optional.empty());

        MediaShareService.ShareResult shareResult = mediaShareService.share(OWNER, new MediaShareRequest(MediaKind.IMAGE, IMAGE_ID, " bob "));

        ArgumentCaptor<MediaShare> saved = ArgumentCaptor.forClass(MediaShare.class);
        verify(mediaShareRepository).save(saved.capture());

        assertThat(shareResult.created()).isTrue();
        assertThat(saved.getValue().getGeneratedImageId()).isEqualTo(IMAGE_ID);
        assertThat(saved.getValue().getGeneratedVideoId()).isNull();
        assertThat(saved.getValue().getOwnerUserId()).isEqualTo(OWNER);
        assertThat(saved.getValue().getRecipientUserId()).isEqualTo(RECIPIENT);
        assertThat(saved.getValue().getCreated().toInstant()).isEqualTo(NOW);

        MediaShareSummary summary = shareResult.share();
        assertThat(summary.kind()).isEqualTo(MediaKind.IMAGE);
        assertThat(summary.sharedByMe()).isTrue();
        assertThat(summary.recipientUsername()).isEqualTo("bob");
        assertThat(summary.contentUrl()).isEqualTo("/izzybot/media/shares/" + summary.shareId() + "/content");
        assertThat(summary.thumbnailUrl()).isNull();
    }

    @Test
    void sharingAgainWithTheSamePersonReturnsTheExistingShare() {
        MediaShare existing = imageShare();
        when(generatedImageRepository.findByIdAndUserId(IMAGE_ID, OWNER)).thenReturn(Optional.of(image()));
        when(userProfileRepository.findActiveUserIdByUsername("bob")).thenReturn(Optional.of(RECIPIENT));
        when(mediaShareRepository.findByGeneratedImageIdAndRecipientUserId(IMAGE_ID, RECIPIENT)).thenReturn(Optional.of(existing));

        MediaShareService.ShareResult shareResult = mediaShareService.share(OWNER, new MediaShareRequest(MediaKind.IMAGE, IMAGE_ID, "bob"));

        assertThat(shareResult.created()).isFalse();
        assertThat(shareResult.share().shareId()).isEqualTo(SHARE_ID);
        verify(mediaShareRepository, never()).save(any());
    }

    @Test
    void refusesToShareSomeoneElsesImage() {
        when(generatedImageRepository.findByIdAndUserId(IMAGE_ID, STRANGER)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> mediaShareService.share(STRANGER, new MediaShareRequest(MediaKind.IMAGE, IMAGE_ID, "bob")))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(mediaShareRepository, never()).save(any());
    }

    @Test
    void refusesAnUnknownUsernameAndTheOwnersOwn() {
        when(generatedImageRepository.findByIdAndUserId(IMAGE_ID, OWNER)).thenReturn(Optional.of(image()));
        when(userProfileRepository.findActiveUserIdByUsername("ada")).thenReturn(Optional.of(OWNER));
        when(userProfileRepository.findActiveUserIdByUsername("nobody")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> mediaShareService.share(OWNER, new MediaShareRequest(MediaKind.IMAGE, IMAGE_ID, "ada")))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> mediaShareService.share(OWNER, new MediaShareRequest(MediaKind.IMAGE, IMAGE_ID, "nobody")))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void refusesARequestWithoutAUsername() {
        assertThatThrownBy(() -> mediaShareService.share(OWNER, new MediaShareRequest(MediaKind.IMAGE, IMAGE_ID, "  ")))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void refusesToShareAVideoThatIsNotFinished() {
        GeneratedVideo generatedVideo = video();
        generatedVideo.setStatus(VideoStatus.IN_PROGRESS);
        when(generatedVideoRepository.findByIdAndUserId(VIDEO_ID, OWNER)).thenReturn(Optional.of(generatedVideo));

        assertThatThrownBy(() -> mediaShareService.share(OWNER, new MediaShareRequest(MediaKind.VIDEO, VIDEO_ID, "bob")))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void sharesAFinishedVideoWithAThumbnail() {
        when(generatedVideoRepository.findByIdAndUserId(VIDEO_ID, OWNER)).thenReturn(Optional.of(video()));
        when(userProfileRepository.findActiveUserIdByUsername("bob")).thenReturn(Optional.of(RECIPIENT));
        when(mediaShareRepository.findByGeneratedVideoIdAndRecipientUserId(VIDEO_ID, RECIPIENT)).thenReturn(Optional.empty());

        MediaShareSummary summary = mediaShareService.share(OWNER, new MediaShareRequest(MediaKind.VIDEO, VIDEO_ID, "bob")).share();

        assertThat(summary.kind()).isEqualTo(MediaKind.VIDEO);
        assertThat(summary.seconds()).isEqualTo(5);
        assertThat(summary.thumbnailUrl()).isEqualTo("/izzybot/media/shares/" + summary.shareId() + "/thumbnail");
    }

    @Test
    void theRecipientSeesTheShareWithoutThePrompt() {
        when(mediaShareRepository.findViewable(SHARE_ID, RECIPIENT)).thenReturn(Optional.of(imageShare()));
        when(generatedImageRepository.findById(IMAGE_ID)).thenReturn(Optional.of(image()));

        MediaShareSummary summary = mediaShareService.get(SHARE_ID, RECIPIENT);

        assertThat(summary.sharedByMe()).isFalse();
        assertThat(summary.ownerUsername()).isEqualTo("ada");
        assertThat(summary.name()).isEqualTo("Sunset");
        assertThat(summary.toString()).doesNotContain("a secret prompt");
    }

    @Test
    void anyoneElseGetsNotFound() {
        when(mediaShareRepository.findViewable(SHARE_ID, STRANGER)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> mediaShareService.get(SHARE_ID, STRANGER))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> mediaShareService.image(SHARE_ID, STRANGER)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> mediaShareService.videoId(SHARE_ID, STRANGER)).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void anImageShareHasNoVideo() {
        when(mediaShareRepository.findViewable(SHARE_ID, RECIPIENT)).thenReturn(Optional.of(imageShare()));

        assertThatThrownBy(() -> mediaShareService.videoId(SHARE_ID, RECIPIENT))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void onlyTheOwnerCanRevoke() {
        MediaShare share = imageShare();
        when(mediaShareRepository.findByIdAndOwnerUserId(SHARE_ID, OWNER)).thenReturn(Optional.of(share));
        when(mediaShareRepository.findByIdAndOwnerUserId(SHARE_ID, RECIPIENT)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> mediaShareService.revoke(SHARE_ID, RECIPIENT)).isInstanceOf(ResponseStatusException.class);
        verify(mediaShareRepository, never()).delete(any());

        mediaShareService.revoke(SHARE_ID, OWNER);
        verify(mediaShareRepository).delete(share);
    }

    @Test
    void listsWhoAnItemIsSharedWith() {
        when(mediaShareRepository.findByGeneratedImageIdAndOwnerUserIdOrderByCreatedDesc(IMAGE_ID, OWNER))
                .thenReturn(List.of(imageShare()));
        when(generatedImageRepository.findById(IMAGE_ID)).thenReturn(Optional.of(image()));
        when(userProfileService.username(OWNER)).thenReturn(Optional.of("ada"));

        List<MediaShareSummary> shares = mediaShareService.forMedia(OWNER, MediaKind.IMAGE, IMAGE_ID);

        assertThat(shares).singleElement().satisfies(share -> {
            assertThat(share.recipientUsername()).isEqualTo("bob");
            assertThat(share.sharedByMe()).isTrue();
        });
    }

    private static MediaShare imageShare() {
        MediaShare mediaShare = new MediaShare();
        mediaShare.setId(SHARE_ID);
        mediaShare.setGeneratedImageId(IMAGE_ID);
        mediaShare.setOwnerUserId(OWNER);
        mediaShare.setRecipientUserId(RECIPIENT);
        mediaShare.setCreated(ZonedDateTime.ofInstant(NOW, ZoneOffset.UTC));
        return mediaShare;
    }

    private static GeneratedImage image() {
        GeneratedImage generatedImage = new GeneratedImage();
        generatedImage.setId(IMAGE_ID);
        generatedImage.setUserId(OWNER);
        generatedImage.setName("Sunset");
        generatedImage.setPrompt("a secret prompt");
        generatedImage.setContentType("image/png");
        generatedImage.setWidth(1024);
        generatedImage.setHeight(1024);
        generatedImage.setFileSizeBytes(4);
        generatedImage.setCreated(ZonedDateTime.ofInstant(NOW, ZoneOffset.UTC));
        return generatedImage;
    }

    private static GeneratedVideo video() {
        GeneratedVideo generatedVideo = new GeneratedVideo();
        generatedVideo.setId(VIDEO_ID);
        generatedVideo.setUserId(OWNER);
        generatedVideo.setStatus(VideoStatus.COMPLETED);
        generatedVideo.setSeconds(5);
        generatedVideo.setSize("1280x720");
        generatedVideo.setContentType("video/mp4");
        generatedVideo.setCreated(ZonedDateTime.ofInstant(NOW, ZoneOffset.UTC));
        return generatedVideo;
    }
}
