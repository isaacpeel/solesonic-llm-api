package com.solesonic.repository.media;

import com.solesonic.model.media.MediaShare;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Scoped to the owner or the recipient at the query, so a share between two other users is a
 * {@code 404}.
 */
public interface MediaShareRepository extends JpaRepository<MediaShare, UUID> {

    @Query("""
            from MediaShare share
            where share.id = :shareId
              and (share.ownerUserId = :userId or share.recipientUserId = :userId)
            """)
    Optional<MediaShare> findViewable(UUID shareId, UUID userId);

    Optional<MediaShare> findByIdAndOwnerUserId(UUID shareId, UUID ownerUserId);

    Optional<MediaShare> findByGeneratedImageIdAndRecipientUserId(UUID generatedImageId, UUID recipientUserId);

    Optional<MediaShare> findByGeneratedVideoIdAndRecipientUserId(UUID generatedVideoId, UUID recipientUserId);

    List<MediaShare> findByGeneratedImageIdAndOwnerUserIdOrderByCreatedDesc(UUID generatedImageId, UUID ownerUserId);

    List<MediaShare> findByGeneratedVideoIdAndOwnerUserIdOrderByCreatedDesc(UUID generatedVideoId, UUID ownerUserId);
}
