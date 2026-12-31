package com.solesonic.repository.scheduled;

import com.solesonic.model.scheduled.ScheduledAction;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Everything but the two due queries is scoped by {@code userId}. */
public interface ScheduledActionRepository extends JpaRepository<ScheduledAction, UUID> {

    List<ScheduledAction> findByUserIdOrderByNextRunAtAsc(UUID userId);

    long countByUserId(UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select action from ScheduledAction action where action.id = :id and action.userId = :userId")
    Optional<ScheduledAction> lockByIdAndUserId(UUID id, UUID userId);

    @Query(nativeQuery = true, value = """
            select action.*
              from scheduled_action action
             where action.status = 'ACTIVE'
               and action.kind = 'REMINDER'
               and action.next_run_at <= :now
             order by action.next_run_at
             limit 1
               for update of action skip locked
            """)
    Optional<ScheduledAction> findDueReminder(ZonedDateTime now);

    /** A prompt whose owner has no model key waits until they have one. */
    @Query(nativeQuery = true, value = """
            select action.*
              from scheduled_action action
             where action.status = 'ACTIVE'
               and action.kind = 'PROMPT'
               and action.next_run_at <= :now
               and exists (select 1 from user_llm_key llm_key where llm_key.user_id = action.user_id)
             order by action.next_run_at
             limit 1
               for update of action skip locked
            """)
    Optional<ScheduledAction> findDuePrompt(ZonedDateTime now);

    @Modifying
    @Query("update ScheduledAction action set action.status = com.solesonic.model.scheduled.ActionStatus.PAUSED, action.updated = :now "
            + "where action.userId = :userId and action.status = com.solesonic.model.scheduled.ActionStatus.ACTIVE")
    int pauseAll(UUID userId, ZonedDateTime now);
}
