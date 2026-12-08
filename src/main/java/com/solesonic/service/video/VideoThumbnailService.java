package com.solesonic.service.video;

import com.solesonic.model.video.GeneratedVideo;
import com.solesonic.model.video.VideoStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/**
 * Video thumbnails: a still of the clip, made by the video service (its {@code thumbnail} content
 * variant) and fetched from it directly the first time it is asked for, then served from beside the
 * clip. Not through LiteLLM: its content route ignores {@code variant} and returns the MP4. Fetching on
 * first request rather than at completion gives videos made before thumbnails existed one as well.
 */
@Service
public class VideoThumbnailService {
    private static final Logger log = LoggerFactory.getLogger(VideoThumbnailService.class);

    private static final String IMAGE_TYPE_PREFIX = "image/";

    private final GeneratedVideoService generatedVideoService;
    private final VideoServiceDetailsClient videoServiceDetailsClient;

    public VideoThumbnailService(GeneratedVideoService generatedVideoService,
                                 VideoServiceDetailsClient videoServiceDetailsClient) {
        this.generatedVideoService = generatedVideoService;
        this.videoServiceDetailsClient = videoServiceDetailsClient;
    }

    /**
     * The caller's own video's thumbnail; {@code 404} for anyone else's.
     */
    public Thumbnail thumbnail(UUID videoId) {
        return thumbnailOf(generatedVideoService.get(videoId));
    }

    /**
     * Any user's video's thumbnail, for the {@code image-admin} role.
     */
    public Thumbnail thumbnailAny(UUID videoId) {
        return thumbnailOf(generatedVideoService.getAny(videoId));
    }

    /*
     * A stored thumbnail is only trusted when it is recorded as an image: one recorded as anything else
     * (an MP4 LiteLLM handed back in its place) is fetched again.
     */
    private Thumbnail thumbnailOf(GeneratedVideo generatedVideo) {
        UUID videoId = generatedVideo.getId();

        if (generatedVideo.getStatus() != VideoStatus.COMPLETED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Video " + videoId + " is not ready");
        }

        Path path = generatedVideoService.thumbnailPath(videoId);
        String storedContentType = generatedVideo.getThumbnailContentType();

        if (storedContentType != null && storedContentType.startsWith(IMAGE_TYPE_PREFIX) && Files.isRegularFile(path)) {
            return new Thumbnail(path, storedContentType, generatedVideo.getSha256());
        }

        return new Thumbnail(path, fetch(generatedVideo, path), generatedVideo.getSha256());
    }

    private String fetch(GeneratedVideo generatedVideo, Path path) {
        UUID videoId = generatedVideo.getId();

        try {
            Files.createDirectories(path.getParent());
        } catch (IOException ioException) {
            throw unavailable(videoId, ioException.getMessage());
        }

        String contentType = videoServiceDetailsClient.downloadThumbnailTo(generatedVideo.getProviderVideoId(), path)
                .orElseThrow(() -> unavailable(videoId, "the video service had none"));

        generatedVideoService.recordThumbnail(videoId, contentType);
        log.info("Fetched the thumbnail of video {} ({})", videoId, contentType);

        return contentType;
    }

    private static ResponseStatusException unavailable(UUID videoId, String reason) {
        log.warn("No thumbnail for video {}: {}", videoId, reason);
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "No thumbnail for video " + videoId);
    }

    /**
     * @param sha256 the clip's digest: a thumbnail never changes once made, so it names the version
     */
    public record Thumbnail(Path path, String contentType, String sha256) {
    }
}
