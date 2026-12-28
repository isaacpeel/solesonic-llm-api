package com.solesonic.service.video;

import com.solesonic.model.video.GeneratedVideo;
import com.solesonic.model.video.GeneratedVideoSummary;
import com.solesonic.model.video.VideoGenerationErrorCode;
import com.solesonic.model.user.UserFilter;
import com.solesonic.model.video.VideoStatus;
import com.solesonic.repository.video.GeneratedVideoRepository;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.user.UserProfileService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Stores video jobs and their clips, and reads them back.
 * <p>
 * A row is written when the video service accepts a job and updated by {@link VideoJobPoller} until
 * the job ends. The finished MP4 is downloaded once into {@code solesonic.llm.video.storage-directory}
 * as {@code <id>.mp4}: clips are tens of megabytes, too big for the database, and a local file can be
 * served with range requests so a player can seek.
 */
@Service
public class GeneratedVideoService {
    private static final Logger log = LoggerFactory.getLogger(GeneratedVideoService.class);

    private static final String VIDEOS_PATH = "/videos/";
    private static final String CONTENT_SUFFIX = "/content";
    private static final String THUMBNAIL_SUFFIX = "/thumbnail";
    static final String MP4 = "video/mp4";

    private final GeneratedVideoRepository generatedVideoRepository;
    private final UserRequestContext userRequestContext;
    private final UserProfileService userProfileService;
    private final VideoServiceDetailsClient videoServiceDetailsClient;
    private final Path storageDirectory;
    private final String contextPath;

    public GeneratedVideoService(GeneratedVideoRepository generatedVideoRepository,
                                 UserRequestContext userRequestContext,
                                 UserProfileService userProfileService,
                                 VideoServiceDetailsClient videoServiceDetailsClient,
                                 @Value("${solesonic.llm.video.storage-directory}") Path storageDirectory,
                                 @Value("${server.servlet.context-path}") String contextPath) {
        this.generatedVideoRepository = generatedVideoRepository;
        this.userRequestContext = userRequestContext;
        this.userProfileService = userProfileService;
        this.videoServiceDetailsClient = videoServiceDetailsClient;
        this.storageDirectory = storageDirectory.toAbsolutePath().normalize();
        this.contextPath = contextPath;
    }

    /**
     * Records a job the video service has accepted.
     *
     * @param chatId        the conversation, or null
     * @param chatMessageId the message it belongs under; null mid-turn, when {@link #bind} claims it later
     */
    @Transactional
    public GeneratedVideo create(UUID userId, UUID chatId, UUID chatMessageId, String prompt, String model,
                                 LiteLlmVideoClient.ProviderVideo providerVideo, int seconds, String size,
                                 UUID referenceAttachmentId, UUID referenceImageId, String liteLlmSessionId) {
        GeneratedVideo generatedVideo = new GeneratedVideo();
        generatedVideo.setUserId(userId);
        generatedVideo.setChatId(chatId);
        generatedVideo.setChatMessageId(chatMessageId);
        generatedVideo.setPrompt(prompt);
        generatedVideo.setModel(model);
        generatedVideo.setProviderVideoId(providerVideo.id());
        generatedVideo.setLiteLlmSessionId(liteLlmSessionId);
        generatedVideo.setStatus(providerVideo.status());
        generatedVideo.setProgress(providerVideo.progress());
        generatedVideo.setSeconds(seconds);
        generatedVideo.setSize(size);
        generatedVideo.setReferenceAttachmentId(referenceAttachmentId);
        generatedVideo.setReferenceImageId(referenceImageId);
        generatedVideo.setCreated(ZonedDateTime.now());

        GeneratedVideo stored = generatedVideoRepository.save(generatedVideo);

        log.info("Recorded video {} ({} s) for user {} on chat {}", stored.getId(), seconds, userId, chatId);

        return stored;
    }

    @Transactional
    public GeneratedVideo recordProgress(UUID videoId, VideoStatus status, int progress) {
        GeneratedVideo generatedVideo = require(videoId);
        generatedVideo.setStatus(status);
        generatedVideo.setProgress(progress);

        return generatedVideoRepository.save(generatedVideo);
    }

    @Transactional
    public GeneratedVideo complete(UUID videoId, long fileSizeBytes, String sha256, String revisedPrompt) {
        GeneratedVideo generatedVideo = require(videoId);
        generatedVideo.setRevisedPrompt(revisedPrompt);
        generatedVideo.setStatus(VideoStatus.COMPLETED);
        generatedVideo.setProgress(100);
        generatedVideo.setContentType(MP4);
        generatedVideo.setFileSizeBytes(fileSizeBytes);
        generatedVideo.setSha256(sha256);
        generatedVideo.setCompleted(ZonedDateTime.now());

        return generatedVideoRepository.save(generatedVideo);
    }

    @Transactional
    public GeneratedVideo fail(UUID videoId, VideoGenerationErrorCode errorCode) {
        GeneratedVideo generatedVideo = require(videoId);
        generatedVideo.setStatus(VideoStatus.FAILED);
        generatedVideo.setErrorCode(errorCode);
        generatedVideo.setCompleted(ZonedDateTime.now());

        return generatedVideoRepository.save(generatedVideo);
    }

    @Transactional(readOnly = true)
    public List<GeneratedVideo> pending() {
        return generatedVideoRepository.findPending();
    }

    @Transactional(readOnly = true)
    public long countPending() {
        return generatedVideoRepository.countPending();
    }

    @Transactional(readOnly = true)
    public long countPendingForUser(UUID userId) {
        return generatedVideoRepository.countPendingByUserId(userId);
    }

    /**
     * The caller's own video; {@code 404} for anyone else's.
     */
    @Transactional(readOnly = true)
    public GeneratedVideo get(UUID videoId) {
        return generatedVideoRepository.findByIdAndUserId(videoId, userRequestContext.getUserId())
                .orElseThrow(() -> notFound(videoId));
    }

    /**
     * The status the client polls. A pending video carries the video service's live reading, which is
     * finer than the poller's stored one. Deliberately not transactional: no pooled connection is held
     * while the video service answers.
     */
    public GeneratedVideoSummary metadata(UUID videoId) {
        GeneratedVideo generatedVideo = get(videoId);
        GeneratedVideoSummary generatedVideoSummary = summary(generatedVideo);

        if (!isPending(generatedVideo) || generatedVideo.getProviderVideoId() == null) {
            return generatedVideoSummary;
        }

        return videoServiceDetailsClient.progress(generatedVideo.getProviderVideoId())
                .map(liveProgress -> generatedVideoSummary.withLiveProgress(
                        Math.max(generatedVideoSummary.progress(), Math.min(99, liveProgress.progress())), liveProgress.message()))
                .orElse(generatedVideoSummary);
    }

    private static boolean isPending(GeneratedVideo generatedVideo) {
        return generatedVideo.getStatus() == VideoStatus.QUEUED || generatedVideo.getStatus() == VideoStatus.IN_PROGRESS;
    }

    /**
     * The caller's finished clip on disk.
     */
    @Transactional(readOnly = true)
    public Path content(UUID videoId) {
        return readyClip(get(videoId));
    }

    /**
     * Any user's video, for the {@code image-admin} role.
     */
    @Transactional(readOnly = true)
    public GeneratedVideo getAny(UUID videoId) {
        return require(videoId);
    }

    /**
     * Any user's finished clip on disk, for the {@code image-admin} role.
     */
    @Transactional(readOnly = true)
    public Path contentAny(UUID videoId) {
        return readyClip(require(videoId));
    }

    private Path readyClip(GeneratedVideo generatedVideo) {
        UUID videoId = generatedVideo.getId();
        Path clip = clipPath(videoId);

        if (generatedVideo.getStatus() != VideoStatus.COMPLETED || !Files.isRegularFile(clip)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Video " + videoId + " is not ready");
        }

        return clip;
    }

    /**
     * Where a video's thumbnail is, or is downloaded to. Its MIME type is on the row.
     */
    public Path thumbnailPath(UUID videoId) {
        return storageDirectory.resolve(videoId + ".thumbnail");
    }

    @Transactional
    public GeneratedVideo recordThumbnail(UUID videoId, String thumbnailContentType) {
        GeneratedVideo generatedVideo = require(videoId);
        generatedVideo.setThumbnailContentType(thumbnailContentType);

        return generatedVideoRepository.save(generatedVideo);
    }

    /**
     * Where a video's MP4 is, or is downloaded to.
     */
    public Path clipPath(UUID videoId) {
        return storageDirectory.resolve(videoId + ".mp4");
    }

    /**
     * Videos bound to the turns of this conversation, for hydrating history.
     */
    @Transactional(readOnly = true)
    public List<GeneratedVideoSummary> forChat(UUID chatId) {
        return generatedVideoRepository.findBoundByChatId(chatId).stream().map(this::summary).toList();
    }

    /**
     * Videos requested since a turn began — what that turn's {@code RUN_FINISHED} payload carries.
     */
    @Transactional(readOnly = true)
    public List<GeneratedVideoSummary> forChatSince(UUID chatId, ZonedDateTime since) {
        return generatedVideoRepository.findByChatIdSince(chatId, since).stream().map(this::summary).toList();
    }

    /**
     * Attaches every unbound video of this chat to the assistant turn that has just been written.
     */
    @Transactional
    public void bind(UUID chatId, UUID chatMessageId) {
        int bound = generatedVideoRepository.bind(chatId, chatMessageId);

        if (bound > 0) {
            log.info("Bound {} generated video(s) to chat message {}", bound, chatMessageId);
        }
    }

    /**
     * Discards every video of a conversation that is being deleted, with its clip. Not user-scoped:
     * the caller has established that the conversation may be deleted.
     */
    @Transactional
    public void deleteForChat(UUID chatId) {
        deleteAll(generatedVideoRepository.findByChatId(chatId), "chat " + chatId);
    }

    /**
     * Discards every video of a message that is being deleted, with its clip.
     */
    @Transactional
    public void deleteForChatMessage(UUID chatMessageId) {
        deleteAll(generatedVideoRepository.findByChatMessageId(chatMessageId), "chat message " + chatMessageId);
    }

    /**
     * The caller's own videos, newest first.
     */
    @Transactional(readOnly = true)
    public Page<GeneratedVideoSummary> list(UUID userId, Pageable pageable) {
        return generatedVideoRepository.findByUserIdOrderByCreatedDesc(userId, pageable).map(this::summary);
    }

    /**
     * Deletes the caller's own video and its clip. A video still rendering finishes in the video
     * service, but nothing here waits for it any more.
     */
    @Transactional
    public void deleteForUser(UUID videoId, UUID userId) {
        GeneratedVideo generatedVideo = generatedVideoRepository.findByIdAndUserId(videoId, userId)
                .orElseThrow(() -> notFound(videoId));

        deleteAll(List.of(generatedVideo), "user " + userId);
    }

    /**
     * Every user's videos, newest first, for the {@code image-admin} role. {@code userIdFilter} or
     * {@code username} narrows the listing to one user. The only listing that names each video's owner.
     */
    @Transactional(readOnly = true)
    public Page<GeneratedVideoSummary> listAll(UUID userIdFilter, String username, Pageable pageable) {
        UserFilter userFilter = userProfileService.filter(userIdFilter, username);

        if (userFilter.matchesNobody()) {
            return Page.empty(pageable);
        }

        Page<GeneratedVideo> videos = userFilter.userId() == null
                ? generatedVideoRepository.findAllByOrderByCreatedDesc(pageable)
                : generatedVideoRepository.findByUserIdOrderByCreatedDesc(userFilter.userId(), pageable);

        Map<UUID, String> usernames = userProfileService.usernames(videos.map(GeneratedVideo::getUserId).getContent());

        return videos.map(generatedVideo -> summary(generatedVideo).withUsername(usernames.get(generatedVideo.getUserId())));
    }

    /**
     * Renames the caller's own video; {@code 404} for anyone else's.
     */
    @Transactional
    public GeneratedVideoSummary renameForUser(UUID videoId, UUID userId, String name) {
        GeneratedVideo generatedVideo = generatedVideoRepository.findByIdAndUserId(videoId, userId)
                .orElseThrow(() -> notFound(videoId));

        return rename(generatedVideo, name);
    }

    /**
     * Renames any user's video, for the {@code image-admin} role. Names the owner, like the admin listing.
     */
    @Transactional
    public GeneratedVideoSummary rename(UUID videoId, String name) {
        GeneratedVideo generatedVideo = require(videoId);
        UUID ownerId = generatedVideo.getUserId();

        return rename(generatedVideo, name)
                .withUsername(userProfileService.usernames(List.of(ownerId)).get(ownerId));
    }

    /**
     * Deletes any user's video and its clip, for the {@code image-admin} role.
     */
    @Transactional
    public void delete(UUID videoId) {
        deleteAll(List.of(require(videoId)), "admin request");
    }

    private GeneratedVideoSummary rename(GeneratedVideo generatedVideo, String name) {
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A name is required");
        }

        generatedVideo.setName(name.strip());

        log.info("Renaming generated video {} to {}", generatedVideo.getId(), generatedVideo.getName());

        return summary(generatedVideoRepository.save(generatedVideo));
    }

    public GeneratedVideoSummary summary(GeneratedVideo generatedVideo) {
        VideoGenerationErrorCode errorCode = generatedVideo.getErrorCode();

        return new GeneratedVideoSummary(
                generatedVideo.getId(),
                generatedVideo.getUserId(),
                generatedVideo.getChatId(),
                generatedVideo.getChatMessageId(),
                contextPath + VIDEOS_PATH + generatedVideo.getId() + CONTENT_SUFFIX,
                generatedVideo.getPrompt(),
                generatedVideo.getRevisedPrompt(),
                generatedVideo.getModel(),
                generatedVideo.getStatus(),
                generatedVideo.getProgress(),
                errorCode,
                errorCode == null ? null : errorCode.userMessage(),
                generatedVideo.getSeconds(),
                generatedVideo.getSize(),
                generatedVideo.getFileSizeBytes(),
                generatedVideo.getReferenceAttachmentId(),
                generatedVideo.getReferenceImageId(),
                generatedVideo.getCreated(),
                generatedVideo.getCompleted(),
                generatedVideo.getName(),
                null,
                generatedVideo.getContentType(),
                generatedVideo.getStatus() == VideoStatus.COMPLETED
                        ? contextPath + VIDEOS_PATH + generatedVideo.getId() + THUMBNAIL_SUFFIX
                        : null,
                generatedVideo.getThumbnailContentType(),
                null);
    }

    private void deleteAll(List<GeneratedVideo> generatedVideos, String owner) {
        if (generatedVideos.isEmpty()) {
            return;
        }

        generatedVideoRepository.deleteAll(generatedVideos);
        generatedVideos.forEach(generatedVideo -> deleteClip(generatedVideo.getId()));

        log.info("Deleted {} generated video(s) of {}", generatedVideos.size(), owner);
    }

    private void deleteClip(UUID videoId) {
        try {
            Files.deleteIfExists(clipPath(videoId));
            Files.deleteIfExists(thumbnailPath(videoId));
        } catch (IOException ioException) {
            log.warn("Could not delete the files of video {}: {}", videoId, ioException.getMessage());
        }
    }

    private GeneratedVideo require(UUID videoId) {
        return generatedVideoRepository.findById(videoId).orElseThrow(() -> notFound(videoId));
    }

    private static ResponseStatusException notFound(UUID videoId) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Generated video not found: " + videoId);
    }
}
