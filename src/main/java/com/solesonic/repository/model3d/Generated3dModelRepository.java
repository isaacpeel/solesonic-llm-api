package com.solesonic.repository.model3d;

import com.solesonic.model.model3d.Generated3dModel;
import com.solesonic.model.model3d.Model3dStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface Generated3dModelRepository extends JpaRepository<Generated3dModel, UUID> {

    Optional<Generated3dModel> findByIdAndUserId(UUID modelId, UUID userId);

    /**
     * Jobs still being made, oldest first: the poller's work list.
     */
    @Query("""
            from Generated3dModel model
            where model.status in (com.solesonic.model.model3d.Model3dStatus.QUEUED,
                                   com.solesonic.model.model3d.Model3dStatus.IN_PROGRESS)
            order by model.created asc
            """)
    List<Generated3dModel> findPending();

    @Query("""
            select count(model) from Generated3dModel model
            where model.userId = :userId
              and model.status in (com.solesonic.model.model3d.Model3dStatus.QUEUED,
                                   com.solesonic.model.model3d.Model3dStatus.IN_PROGRESS)
            """)
    long countPendingByUserId(UUID userId);

    /**
     * Models bound to the turns of a conversation, for hydrating history.
     */
    @Query("""
            from Generated3dModel model
            where model.chatId = :chatId and model.chatMessageId is not null
            order by model.created asc
            """)
    List<Generated3dModel> findBoundByChatId(UUID chatId);

    /**
     * Models requested during one turn, for its {@code RUN_FINISHED} payload.
     */
    @Query("""
            from Generated3dModel model
            where model.chatId = :chatId and model.created >= :since
            order by model.created asc
            """)
    List<Generated3dModel> findByChatIdSince(UUID chatId, ZonedDateTime since);

    Page<Generated3dModel> findByUserIdOrderByCreatedDesc(UUID userId, Pageable pageable);

    /**
     * Every user's models, newest first, for the {@code image-admin} listing.
     */
    Page<Generated3dModel> findAllByOrderByCreatedDesc(Pageable pageable);

    /**
     * Everyone who owns at least one model, for the admin gallery's user filter.
     */
    @Query("select distinct model.userId from Generated3dModel model")
    List<UUID> findOwnerIds();

    List<Generated3dModel> findByChatId(UUID chatId);

    List<Generated3dModel> findByChatIdAndUserIdAndStatusOrderByCreatedDesc(UUID chatId, UUID userId, Model3dStatus status);

    List<Generated3dModel> findByChatMessageId(UUID chatMessageId);

    /**
     * Claims every model requested in this chat and not yet attached to a message.
     */
    @Modifying
    @Query("""
            update Generated3dModel model
               set model.chatMessageId = :chatMessageId
             where model.chatId = :chatId
               and model.chatMessageId is null
           """)
    int bind(UUID chatId, UUID chatMessageId);
}
