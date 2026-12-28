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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/**
 * Generated images and videos shared with one chosen user. A share opens for its recipient and its
 * owner only; for anyone else every path here is a {@code 404}. The caller is always the token's
 * subject: no path carries a user id to disagree with it.
 * <p>
 * Shared bytes are revalidated on every use rather than cached as immutable, so a revoked share stops
 * opening at once instead of living on in the recipient's browser cache.
 */
@RestController
@RequestMapping(MediaShareController.SHARES)
public class MediaShareController {
    private static final Logger log = LoggerFactory.getLogger(MediaShareController.class);

    static final String SHARES = "/media/shares";

    private static final MediaType VIDEO_MP4 = MediaType.parseMediaType("video/mp4");

    private final MediaShareService mediaShareService;
    private final GeneratedVideoService generatedVideoService;
    private final VideoThumbnailService videoThumbnailService;
    private final UserRequestContext userRequestContext;

    public MediaShareController(MediaShareService mediaShareService,
                                GeneratedVideoService generatedVideoService,
                                VideoThumbnailService videoThumbnailService,
                                UserRequestContext userRequestContext) {
        this.mediaShareService = mediaShareService;
        this.generatedVideoService = generatedVideoService;
        this.videoThumbnailService = videoThumbnailService;
        this.userRequestContext = userRequestContext;
    }

    /**
     * Shares one of the caller's own items with a user, by username. {@code 201} for a new share,
     * {@code 200} with the existing one when the item is already shared with that person.
     */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<MediaShareSummary> share(@RequestBody MediaShareRequest mediaShareRequest) {
        log.info("Sharing generated media for user {}", userRequestContext.getUserId());

        MediaShareService.ShareResult shareResult = mediaShareService.share(userRequestContext.getUserId(), mediaShareRequest);

        return ResponseEntity.status(shareResult.created() ? HttpStatus.CREATED : HttpStatus.OK).body(shareResult.share());
    }

    /**
     * Who the caller has shared one of their own items with.
     */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<List<MediaShareSummary>> forMedia(@RequestParam MediaKind kind, @RequestParam UUID mediaId) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(mediaShareService.forMedia(userRequestContext.getUserId(), kind, mediaId));
    }

    @GetMapping(path = "/{shareId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<MediaShareSummary> get(@PathVariable UUID shareId) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(mediaShareService.get(shareId, userRequestContext.getUserId()));
    }

    /**
     * The shared image's bytes or video's MP4. A video answers range requests with {@code 206}.
     */
    @GetMapping("/{shareId}/content")
    public ResponseEntity<?> content(@PathVariable UUID shareId) {
        UUID userId = userRequestContext.getUserId();
        if (mediaShareService.kind(shareId, userId) == MediaKind.IMAGE) {
            GeneratedImage generatedImage = mediaShareService.image(shareId, userId);

            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType(generatedImage.getContentType()))
                    .eTag("\"" + generatedImage.getSha256() + "\"")
                    .cacheControl(CacheControl.noCache().cachePrivate())
                    .body(generatedImage.getImageData());
        }

        UUID videoId = mediaShareService.videoId(shareId, userId);
        Path clip = generatedVideoService.contentAny(videoId);
        GeneratedVideo generatedVideo = generatedVideoService.getAny(videoId);

        return ResponseEntity.ok()
                .contentType(generatedVideo.getContentType() == null ? VIDEO_MP4 : MediaType.parseMediaType(generatedVideo.getContentType()))
                .eTag("\"" + generatedVideo.getSha256() + "\"")
                .cacheControl(CacheControl.noCache().cachePrivate())
                .body(new FileSystemResource(clip));
    }

    /**
     * A still of a shared video. {@code 404} for an image share, or when the video has none.
     */
    @GetMapping("/{shareId}/thumbnail")
    public ResponseEntity<Resource> thumbnail(@PathVariable UUID shareId) {
        UUID videoId = mediaShareService.videoId(shareId, userRequestContext.getUserId());
        VideoThumbnailService.Thumbnail thumbnail = videoThumbnailService.thumbnailAny(videoId);

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(thumbnail.contentType()))
                .eTag("\"" + thumbnail.sha256() + "-thumbnail-" + thumbnail.contentType().replace('/', '-') + "\"")
                .cacheControl(CacheControl.noCache().cachePrivate())
                .body(new FileSystemResource(thumbnail.path()));
    }

    /**
     * Revokes one of the caller's own shares.
     */
    @DeleteMapping("/{shareId}")
    public ResponseEntity<Void> revoke(@PathVariable UUID shareId) {
        log.info("Revoking media share {} for user {}", shareId, userRequestContext.getUserId());

        mediaShareService.revoke(shareId, userRequestContext.getUserId());

        return ResponseEntity.noContent().build();
    }
}
