package com.solesonic.repository.video;

import com.solesonic.model.video.GeneratedVideo;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GeneratedVideoRepository extends JpaRepository<GeneratedVideo, UUID> {

    /**
     * User-scoped like generated images: the clip came out of a free-text prompt somebody typed.
     */
    Optional<GeneratedVideo> findByIdAndUserId(UUID videoId, UUID userId);

    /**
     * Jobs still rendering, oldest first: the poller's work list.
     */
    @Query("""
            from GeneratedVideo video
            where video.status in (com.solesonic.model.video.VideoStatus.QUEUED,
                                   com.solesonic.model.video.VideoStatus.IN_PROGRESS)
            order by video.created asc
            """)
    List<GeneratedVideo> findPending();

    @Query("""
            select count(video) from GeneratedVideo video
            where video.status in (com.solesonic.model.video.VideoStatus.QUEUED,
                                   com.solesonic.model.video.VideoStatus.IN_PROGRESS)
            """)
    long countPending();

    @Query("""
            select count(video) from GeneratedVideo video
            where video.userId = :userId
              and video.status in (com.solesonic.model.video.VideoStatus.QUEUED,
                                   com.solesonic.model.video.VideoStatus.IN_PROGRESS)
            """)
    long countPendingByUserId(UUID userId);

    /**
     * Videos bound to the turns of a conversation, for hydrating history.
     */
    @Query("""
            from GeneratedVideo video
            where video.chatId = :chatId and video.chatMessageId is not null
            order by video.created asc
            """)
    List<GeneratedVideo> findBoundByChatId(UUID chatId);

    /**
     * Videos requested during one turn, for its {@code RUN_FINISHED} payload.
     */
    @Query("""
            from GeneratedVideo video
            where video.chatId = :chatId and video.created >= :since
            order by video.created asc
            """)
    List<GeneratedVideo> findByChatIdSince(UUID chatId, ZonedDateTime since);

    Page<GeneratedVideo> findByUserIdOrderByCreatedDesc(UUID userId, Pageable pageable);

    /**
     * Every user's videos, newest first, for the {@code image-admin} listing.
     */
    Page<GeneratedVideo> findAllByOrderByCreatedDesc(Pageable pageable);

    List<GeneratedVideo> findByChatId(UUID chatId);

    /**
     * Everyone who owns at least one video, for the admin gallery's user filter.
     */
    @Query("select distinct video.userId from GeneratedVideo video")
    List<UUID> findOwnerIds();

    List<GeneratedVideo> findByChatMessageId(UUID chatMessageId);

    /**
     * Claims every video requested in this chat and not yet attached to a message.
     */
    @Modifying
    @Query("""
            update GeneratedVideo video
               set video.chatMessageId = :chatMessageId
             where video.chatId = :chatId
               and video.chatMessageId is null
           """)
    int bind(UUID chatId, UUID chatMessageId);
}
