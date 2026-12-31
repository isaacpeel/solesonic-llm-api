package com.solesonic.service.pipeline;

import com.solesonic.model.pipeline.PipelineRun;
import com.solesonic.model.pipeline.PipelineRunProgress;
import com.solesonic.model.pipeline.PipelineRunSummary;
import com.solesonic.repository.pipeline.PipelineRunRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

/**
 * The deploy runs shown in chats. Only the stored side: the chat services use it, and the MCP client depends on those, so
 * a client in here would be a circular dependency. {@link PipelineRunProgressService} reads the runs' progress.
 */
@Service
public class PipelineRunService {

    private final PipelineRunRepository pipelineRunRepository;

    public PipelineRunService(PipelineRunRepository pipelineRunRepository) {
        this.pipelineRunRepository = pipelineRunRepository;
    }

    /**
     * Stores a run's latest state. A run that the chat already shows keeps its one row, and so its one card.
     *
     * @param chatMessageId the message a new row belongs to, or null while that isn't written
     */
    @Transactional
    public PipelineRunSummary record(UUID userId, UUID chatId, UUID chatMessageId, PipelineRunProgress latest) {
        PipelineRun pipelineRun = pipelineRunRepository
                .findByChatIdAndRepositoryIdAndRunNumber(chatId, latest.id(), latest.run())
                .orElse(null);

        if (pipelineRun == null) {
            pipelineRun = new PipelineRun(userId, chatId, chatMessageId, latest);
        } else {
            pipelineRun.update(latest);
        }

        return pipelineRunRepository.save(pipelineRun).summary();
    }

    /** Drops the ended runs that the reply being written has only checked: it starts a deploy, whose card is the one to show. */
    @Transactional
    public void dropChecked(UUID chatId) {
        List<PipelineRun> checked = pipelineRunRepository.findByChatIdAndChatMessageIdIsNull(chatId).stream()
                .filter(pipelineRun -> !pipelineRun.isActive())
                .toList();

        pipelineRunRepository.deleteAll(checked);
    }

    /** Reads the row again: it may have been bound to its message while the run was being read. */
    @Transactional
    public PipelineRunSummary update(UUID pipelineRunId, UUID userId, PipelineRunProgress latest) {
        PipelineRun pipelineRun = get(pipelineRunId, userId);
        pipelineRun.update(latest);
        return pipelineRunRepository.save(pipelineRun).summary();
    }

    /** The user's own run; {@code 404} for anyone else's. */
    @Transactional(readOnly = true)
    public PipelineRun get(UUID pipelineRunId, UUID userId) {
        return pipelineRunRepository.findByIdAndUserId(pipelineRunId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Pipeline run not found: " + pipelineRunId));
    }

    /** Runs bound to the turns of a conversation, for hydrating history. */
    @Transactional(readOnly = true)
    public List<PipelineRunSummary> forChat(UUID chatId) {
        return pipelineRunRepository.findByChatIdAndChatMessageIdIsNotNullOrderByCreatedAsc(chatId).stream()
                .map(PipelineRun::summary)
                .toList();
    }

    /** Runs first shown since a turn began, for its {@code RUN_FINISHED} payload. */
    @Transactional(readOnly = true)
    public List<PipelineRunSummary> forChatSince(UUID chatId, ZonedDateTime since) {
        return pipelineRunRepository.findByChatIdAndCreatedGreaterThanEqualOrderByCreatedAsc(chatId, since).stream()
                .map(PipelineRun::summary)
                .toList();
    }

    /** Whether a card of this chat still waits for the message it belongs to. */
    @Transactional(readOnly = true)
    public boolean hasUnbound(UUID chatId) {
        return pipelineRunRepository.existsByChatIdAndChatMessageIdIsNull(chatId);
    }

    @Transactional
    public void bind(UUID chatId, UUID chatMessageId) {
        pipelineRunRepository.bind(chatId, chatMessageId);
    }

    @Transactional
    public void deleteForChat(UUID chatId) {
        pipelineRunRepository.deleteByChatId(chatId);
    }

    @Transactional
    public void deleteForChatMessage(UUID chatMessageId) {
        pipelineRunRepository.deleteByChatMessageId(chatMessageId);
    }
}
