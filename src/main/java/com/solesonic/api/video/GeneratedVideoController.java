package com.solesonic.api.video;

import com.solesonic.model.video.GenerateVideoRequest;
import com.solesonic.model.video.GeneratedVideo;
import com.solesonic.model.video.GeneratedVideoSummary;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.chat.events.NotificationService;
import com.solesonic.service.video.GeneratedVideoService;
import com.solesonic.service.video.VideoGenerationService;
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
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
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

    public GeneratedVideoController(VideoGenerationService videoGenerationService,
                                    GeneratedVideoService generatedVideoService,
                                    NotificationService notificationService,
                                    UserRequestContext userRequestContext) {
        this.videoGenerationService = videoGenerationService;
        this.generatedVideoService = generatedVideoService;
        this.notificationService = notificationService;
        this.userRequestContext = userRequestContext;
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
        Path clip = generatedVideoService.content(videoId);
        GeneratedVideo generatedVideo = generatedVideoService.get(videoId);

        return ResponseEntity.ok()
                .contentType(VIDEO_MP4)
                .eTag("\"" + generatedVideo.getSha256() + "\"")
                .cacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePrivate().immutable())
                .body(new FileSystemResource(clip));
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
}
