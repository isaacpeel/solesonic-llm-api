package com.solesonic.repository.pipeline;

import com.solesonic.model.pipeline.PipelineRun;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PipelineRunRepository extends JpaRepository<PipelineRun, UUID> {

    Optional<PipelineRun> findByIdAndUserId(UUID id, UUID userId);

    Optional<PipelineRun> findByChatIdAndRepositoryIdAndRunNumber(UUID chatId, long repositoryId, long runNumber);

    List<PipelineRun> findByChatIdAndChatMessageIdIsNotNullOrderByCreatedAsc(UUID chatId);

    List<PipelineRun> findByChatIdAndCreatedGreaterThanEqualOrderByCreatedAsc(UUID chatId, ZonedDateTime since);

    List<PipelineRun> findByChatIdAndChatMessageIdIsNull(UUID chatId);

    boolean existsByChatIdAndChatMessageIdIsNull(UUID chatId);

    void deleteByChatId(UUID chatId);

    void deleteByChatMessageId(UUID chatMessageId);

    /**
     * Claims every run of this chat that isn't attached to a message yet.
     */
    @Modifying
    @Query("update PipelineRun run set run.chatMessageId = :chatMessageId where run.chatId = :chatId and run.chatMessageId is null")
    int bind(UUID chatId, UUID chatMessageId);
}
