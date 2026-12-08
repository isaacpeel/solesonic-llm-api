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
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Shares a generated image or video with one chosen user. A share is a link that opens for its
 * recipient and its owner only: everyone else, signed in or not, gets the same {@code 404} as for a
 * share that does not exist, so a forwarded link reveals nothing.
 * <p>
 * Only the owner can share an item, and a video only once it is finished. Sharing the same item with
 * the same person again returns the existing share rather than a second link. The owner can revoke a
 * share at any time; deleting the item removes its shares with it (the foreign keys cascade).
 */
@Service
public class MediaShareService {
    private static final Logger log = LoggerFactory.getLogger(MediaShareService.class);

    private static final int MAX_USERNAME_CHARACTERS = 255;
    static final String SHARES_PATH = "/media/shares/";
    static final String CONTENT_SUFFIX = "/content";
    static final String THUMBNAIL_SUFFIX = "/thumbnail";

    private final MediaShareRepository mediaShareRepository;
    private final GeneratedImageRepository generatedImageRepository;
    private final GeneratedVideoRepository generatedVideoRepository;
    private final UserProfileRepository userProfileRepository;
    private final UserProfileService userProfileService;
    private final Clock clock;
    private final String contextPath;

    public MediaShareService(MediaShareRepository mediaShareRepository,
                             GeneratedImageRepository generatedImageRepository,
                             GeneratedVideoRepository generatedVideoRepository,
                             UserProfileRepository userProfileRepository,
                             UserProfileService userProfileService,
                             Clock clock,
                             @Value("${server.servlet.context-path}") String contextPath) {
        this.mediaShareRepository = mediaShareRepository;
        this.generatedImageRepository = generatedImageRepository;
        this.generatedVideoRepository = generatedVideoRepository;
        this.userProfileRepository = userProfileRepository;
        this.userProfileService = userProfileService;
        this.clock = clock;
        this.contextPath = contextPath;
    }

    /**
     * @param created false when the item was already shared with that person and the existing share
     *                is returned
     */
    public record ShareResult(MediaShareSummary share, boolean created) {
    }

    @Transactional
    public ShareResult share(UUID ownerUserId, MediaShareRequest mediaShareRequest) {
        if (mediaShareRequest == null || mediaShareRequest.kind() == null || mediaShareRequest.mediaId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A share needs the image or video to share.");
        }

        if (StringUtils.isBlank(mediaShareRequest.username()) || mediaShareRequest.username().length() > MAX_USERNAME_CHARACTERS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A share needs a username.");
        }

        UUID mediaId = mediaShareRequest.mediaId();
        Object media = ownedMedia(mediaShareRequest.kind(), mediaId, ownerUserId);

        UUID recipientUserId = userProfileRepository.findActiveUserIdByUsername(mediaShareRequest.username().strip())
                .filter(userId -> !userId.equals(ownerUserId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No user with that username."));

        Optional<MediaShare> existing = mediaShareRequest.kind() == MediaKind.IMAGE
                ? mediaShareRepository.findByGeneratedImageIdAndRecipientUserId(mediaId, recipientUserId)
                : mediaShareRepository.findByGeneratedVideoIdAndRecipientUserId(mediaId, recipientUserId);

        if (existing.isPresent()) {
            return new ShareResult(summary(existing.get(), media, ownerUserId), false);
        }

        MediaShare mediaShare = new MediaShare();
        mediaShare.setId(UUID.randomUUID());
        mediaShare.setOwnerUserId(ownerUserId);
        mediaShare.setRecipientUserId(recipientUserId);
        mediaShare.setCreated(ZonedDateTime.now(clock));

        if (mediaShareRequest.kind() == MediaKind.IMAGE) {
            mediaShare.setGeneratedImageId(mediaId);
        } else {
            mediaShare.setGeneratedVideoId(mediaId);
        }

        mediaShare = mediaShareRepository.save(mediaShare);

        log.info("User {} shared {} {} with user {} (share {})", ownerUserId,
                mediaShareRequest.kind(), mediaId, recipientUserId, mediaShare.getId());

        return new ShareResult(summary(mediaShare, media, ownerUserId), true);
    }

    /**
     * The share as its owner or recipient sees it; {@code 404} for anyone else.
     */
    @Transactional(readOnly = true)
    public MediaShareSummary get(UUID shareId, UUID userId) {
        MediaShare mediaShare = viewable(shareId, userId);

        return summary(mediaShare, media(mediaShare), userId);
    }

    /**
     * Whether the share is of an image or a video, for its owner or recipient; {@code 404} for anyone else.
     */
    @Transactional(readOnly = true)
    public MediaKind kind(UUID shareId, UUID userId) {
        return viewable(shareId, userId).kind();
    }

    /**
     * The shared image, for its owner or recipient; {@code 404} for anyone else and for a video share.
     */
    @Transactional(readOnly = true)
    public GeneratedImage image(UUID shareId, UUID userId) {
        MediaShare mediaShare = viewable(shareId, userId);

        if (mediaShare.kind() != MediaKind.IMAGE) {
            throw notFound(shareId);
        }

        return generatedImageRepository.findById(mediaShare.getGeneratedImageId()).orElseThrow(() -> notFound(shareId));
    }

    /**
     * The shared video's id, for its owner or recipient; {@code 404} for anyone else and for an image
     * share. The clip and thumbnail are then read without an owner check, which this has already made.
     */
    @Transactional(readOnly = true)
    public UUID videoId(UUID shareId, UUID userId) {
        MediaShare mediaShare = viewable(shareId, userId);

        if (mediaShare.kind() != MediaKind.VIDEO) {
            throw notFound(shareId);
        }

        return mediaShare.getGeneratedVideoId();
    }

    /**
     * Who the caller has shared one of their own items with, newest first. Empty for an item that is
     * not theirs, the same answer as for one they have not shared.
     */
    @Transactional(readOnly = true)
    public List<MediaShareSummary> forMedia(UUID ownerUserId, MediaKind kind, UUID mediaId) {
        List<MediaShare> shares = kind == MediaKind.IMAGE
                ? mediaShareRepository.findByGeneratedImageIdAndOwnerUserIdOrderByCreatedDesc(mediaId, ownerUserId)
                : mediaShareRepository.findByGeneratedVideoIdAndOwnerUserIdOrderByCreatedDesc(mediaId, ownerUserId);

        if (shares.isEmpty()) {
            return List.of();
        }

        Object media = media(shares.getFirst());
        Map<UUID, String> usernames = userProfileService.usernames(
                shares.stream().map(MediaShare::getRecipientUserId).toList());
        String ownerUsername = userProfileService.username(ownerUserId).orElse(null);

        return shares.stream()
                .map(share -> summary(share, media, ownerUserId, ownerUsername, usernames.get(share.getRecipientUserId())))
                .toList();
    }

    /**
     * Revokes one of the caller's own shares: the link stops opening for its recipient.
     */
    @Transactional
    public void revoke(UUID shareId, UUID ownerUserId) {
        MediaShare mediaShare = mediaShareRepository.findByIdAndOwnerUserId(shareId, ownerUserId)
                .orElseThrow(() -> notFound(shareId));

        mediaShareRepository.delete(mediaShare);

        log.info("User {} revoked media share {}", ownerUserId, shareId);
    }

    private MediaShare viewable(UUID shareId, UUID userId) {
        return mediaShareRepository.findViewable(shareId, userId).orElseThrow(() -> notFound(shareId));
    }

    private Object ownedMedia(MediaKind kind, UUID mediaId, UUID ownerUserId) {
        if (kind == MediaKind.IMAGE) {
            return generatedImageRepository.findByIdAndUserId(mediaId, ownerUserId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Generated image not found: " + mediaId));
        }

        GeneratedVideo generatedVideo = generatedVideoRepository.findByIdAndUserId(mediaId, ownerUserId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Generated video not found: " + mediaId));

        if (generatedVideo.getStatus() != VideoStatus.COMPLETED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only a finished video can be shared.");
        }

        return generatedVideo;
    }

    private Object media(MediaShare mediaShare) {
        UUID shareId = mediaShare.getId();

        if (mediaShare.kind() == MediaKind.IMAGE) {
            return generatedImageRepository.findById(mediaShare.getGeneratedImageId()).orElseThrow(() -> notFound(shareId));
        }

        return generatedVideoRepository.findById(mediaShare.getGeneratedVideoId()).orElseThrow(() -> notFound(shareId));
    }

    private MediaShareSummary summary(MediaShare mediaShare, Object media, UUID viewerUserId) {
        Map<UUID, String> usernames = userProfileService.usernames(
                List.of(mediaShare.getOwnerUserId(), mediaShare.getRecipientUserId()));

        return summary(mediaShare, media, viewerUserId,
                usernames.get(mediaShare.getOwnerUserId()), usernames.get(mediaShare.getRecipientUserId()));
    }

    private MediaShareSummary summary(MediaShare mediaShare, Object media, UUID viewerUserId,
                                      String ownerUsername, String recipientUsername) {
        String sharePath = contextPath + SHARES_PATH + mediaShare.getId();
        boolean sharedByMe = mediaShare.getOwnerUserId().equals(viewerUserId);

        if (media instanceof GeneratedImage generatedImage) {
            return new MediaShareSummary(mediaShare.getId(), MediaKind.IMAGE, generatedImage.getId(),
                    ownerUsername, recipientUsername, sharedByMe, generatedImage.getName(),
                    generatedImage.getContentType(), generatedImage.getWidth(), generatedImage.getHeight(),
                    null, null, generatedImage.getFileSizeBytes(), generatedImage.getCreated(),
                    mediaShare.getCreated(), sharePath + CONTENT_SUFFIX, null);
        }

        GeneratedVideo generatedVideo = (GeneratedVideo) media;

        return new MediaShareSummary(mediaShare.getId(), MediaKind.VIDEO, generatedVideo.getId(),
                ownerUsername, recipientUsername, sharedByMe, generatedVideo.getName(),
                generatedVideo.getContentType(), null, null, generatedVideo.getSeconds(), generatedVideo.getSize(),
                generatedVideo.getFileSizeBytes(), generatedVideo.getCreated(), mediaShare.getCreated(),
                sharePath + CONTENT_SUFFIX, sharePath + THUMBNAIL_SUFFIX);
    }

    private static ResponseStatusException notFound(UUID shareId) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Shared media not found: " + shareId);
    }
}
