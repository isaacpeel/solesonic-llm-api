package com.solesonic.api.video;

import com.solesonic.model.video.GenerateVideoRequest;
import com.solesonic.model.video.GeneratedVideo;
import com.solesonic.model.video.GeneratedVideoSummary;
import com.solesonic.model.video.GeneratedVideoUpdateRequest;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.chat.events.NotificationService;
import com.solesonic.service.video.GeneratedVideoService;
import com.solesonic.service.video.VideoGenerationService;
import com.solesonic.service.video.VideoThumbnailService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;

/**
 * Video generation and the videos it produces. Starting a video answers at once with it
 * {@code queued}; the client polls {@code /videos/{id}/metadata} until it is {@code completed} or
 * {@code failed}, then fetches {@code /videos/{id}/content}. Everything is the caller's own; another
 * user's video is a {@code 404}.
 */
@RestController
@RequestMapping(GeneratedVideoController.VIDEOS)
public class GeneratedVideoController {
    private static final Logger log = LoggerFactory.getLogger(GeneratedVideoController.class);

    static final String VIDEOS = "/videos";

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final MediaType VIDEO_MP4 = MediaType.parseMediaType("video/mp4");

    private final VideoGenerationService videoGenerationService;
    private final GeneratedVideoService generatedVideoService;
    private final NotificationService notificationService;
    private final UserRequestContext userRequestContext;
    private final VideoThumbnailService videoThumbnailService;

    public GeneratedVideoController(VideoGenerationService videoGenerationService,
                                    GeneratedVideoService generatedVideoService,
                                    NotificationService notificationService,
                                    UserRequestContext userRequestContext,
                                    VideoThumbnailService videoThumbnailService) {
        this.videoGenerationService = videoGenerationService;
        this.generatedVideoService = generatedVideoService;
        this.notificationService = notificationService;
        this.userRequestContext = userRequestContext;
        this.videoThumbnailService = videoThumbnailService;
    }

    /**
     * Starts a video outside a chat turn, such as "Animate" on a generated image. With a chat, the
     * pending video is announced on its side channel so every open view of the chat shows it.
     */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<GeneratedVideoSummary> generate(@RequestBody GenerateVideoRequest generateVideoRequest) {
        UUID userId = userRequestContext.getUserId();

        log.info("Starting a video for user {} (image {}, chat {})", userId,
                generateVideoRequest.referenceImageId(), generateVideoRequest.chatId());

        GeneratedVideoSummary generatedVideoSummary = videoGenerationService.start(generateVideoRequest.prompt(),
                generateVideoRequest.seconds(), generateVideoRequest.referenceImageId(), userId,
                generateVideoRequest.chatId(), generateVideoRequest.chatMessageId());

        if (generatedVideoSummary.chatId() != null) {
            notificationService.emitGeneratedVideo(generatedVideoSummary.chatId(), generatedVideoSummary);
        }

        return ResponseEntity.status(HttpStatus.ACCEPTED).body(generatedVideoSummary);
    }

    /**
     * The video's state: what a pending card polls.
     */
    @GetMapping(path = "/{videoId}/metadata", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<GeneratedVideoSummary> metadata(@PathVariable UUID videoId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(generatedVideoService.metadata(videoId));
    }

    /**
     * The finished MP4. Range requests are answered with {@code 206}, so a player can seek. A clip is
     * immutable once written, so it is cached long and revalidated by its digest.
     */
    @GetMapping("/{videoId}/content")
    public ResponseEntity<Resource> content(@PathVariable UUID videoId) {
        return clipResponse(generatedVideoService.content(videoId), generatedVideoService.get(videoId));
    }

    /**
     * A still of the caller's finished clip, fetched from the video service on first request and kept
     * after that. {@code 404} when none can be had, so a client falls back to a placeholder.
     */
    @GetMapping("/{videoId}/thumbnail")
    public ResponseEntity<Resource> thumbnail(@PathVariable UUID videoId) {
        return thumbnailResponse(videoThumbnailService.thumbnail(videoId));
    }

    /**
     * The caller's own videos, newest first: the management listing.
     */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<PagedModel<GeneratedVideoSummary>> list(@PageableDefault(size = DEFAULT_PAGE_SIZE) Pageable pageable) {
        Pageable videoPage = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize());
        Page<GeneratedVideoSummary> summaries = generatedVideoService.list(userRequestContext.getUserId(), videoPage);

        return ResponseEntity.ok(new PagedModel<>(summaries));
    }

    @DeleteMapping("/{videoId}")
    public ResponseEntity<Void> delete(@PathVariable UUID videoId) {
        log.info("Deleting video {} for user {}", videoId, userRequestContext.getUserId());

        generatedVideoService.deleteForUser(videoId, userRequestContext.getUserId());

        return ResponseEntity.noContent().build();
    }

    /**
     * Renames the caller's own video. Rename only: the clip and its provenance never change.
     */
    @PatchMapping(path = "/{videoId}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<GeneratedVideoSummary> rename(@PathVariable UUID videoId,
                                                        @RequestBody GeneratedVideoUpdateRequest updateRequest) {
        log.info("Renaming video {} for user {}", videoId, userRequestContext.getUserId());

        return ResponseEntity.ok(generatedVideoService
                .renameForUser(videoId, userRequestContext.getUserId(), updateRequest.name()));
    }

    /**
     * Every user's videos, newest first. {@code userId} or {@code username} narrows it to one user.
     */
    @PreAuthorize("hasRole('image-admin')")
    @GetMapping(path = "/admin", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<PagedModel<GeneratedVideoSummary>> listAll(@RequestParam(required = false) UUID userId,
                                                                     @RequestParam(required = false) String username,
                                                                     @PageableDefault(size = DEFAULT_PAGE_SIZE) Pageable pageable) {
        Pageable videoPage = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize());

        log.info("Listing videos page {} size {} user {}", videoPage.getPageNumber(), videoPage.getPageSize(), userId);

        return ResponseEntity.ok(new PagedModel<>(generatedVideoService.listAll(userId, username, videoPage)));
    }

    /**
     * Any user's finished MP4, for moderation.
     */
    @PreAuthorize("hasRole('image-admin')")
    @GetMapping("/admin/{videoId}/content")
    public ResponseEntity<Resource> contentAny(@PathVariable UUID videoId) {
        return clipResponse(generatedVideoService.contentAny(videoId), generatedVideoService.getAny(videoId));
    }

    /**
     * A still of any user's finished clip, for moderation.
     */
    @PreAuthorize("hasRole('image-admin')")
    @GetMapping("/admin/{videoId}/thumbnail")
    public ResponseEntity<Resource> thumbnailAny(@PathVariable UUID videoId) {
        return thumbnailResponse(videoThumbnailService.thumbnailAny(videoId));
    }

    /**
     * Renames any user's video, for moderation.
     */
    @PreAuthorize("hasRole('image-admin')")
    @PatchMapping(path = "/admin/{videoId}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<GeneratedVideoSummary> renameAny(@PathVariable UUID videoId,
                                                           @RequestBody GeneratedVideoUpdateRequest updateRequest) {
        log.info("Renaming video {}", videoId);

        return ResponseEntity.ok(generatedVideoService.rename(videoId, updateRequest.name()));
    }

    /**
     * Deletes any user's video and its clip, for moderation.
     */
    @PreAuthorize("hasRole('image-admin')")
    @DeleteMapping("/admin/{videoId}")
    public ResponseEntity<Void> deleteAny(@PathVariable UUID videoId) {
        log.info("Deleting video {}", videoId);

        generatedVideoService.delete(videoId);

        return ResponseEntity.noContent().build();
    }

    /*
     * Revalidated on every use rather than cached as immutable: the thumbnail is fetched on first
     * request, so what an earlier answer held may since have been replaced. The ETag names the type
     * too, so an answer of another type never revalidates as current.
     */
    private static ResponseEntity<Resource> thumbnailResponse(VideoThumbnailService.Thumbnail thumbnail) {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(thumbnail.contentType()))
                .eTag("\"" + thumbnail.sha256() + "-thumbnail-" + thumbnail.contentType().replace('/', '-') + "\"")
                .cacheControl(CacheControl.noCache().cachePrivate())
                .body(new FileSystemResource(thumbnail.path()));
    }

    private static ResponseEntity<Resource> clipResponse(Path clip, GeneratedVideo generatedVideo) {
        return ResponseEntity.ok()
                .contentType(generatedVideo.getContentType() == null ? VIDEO_MP4 : MediaType.parseMediaType(generatedVideo.getContentType()))
                .eTag("\"" + generatedVideo.getSha256() + "\"")
                .cacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePrivate().immutable())
                .body(new FileSystemResource(clip));
    }
}
