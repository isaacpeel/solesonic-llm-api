package com.solesonic.repository.memory;

import com.solesonic.model.memory.MemoryKind;
import com.solesonic.model.memory.MemoryOrigin;
import com.solesonic.model.memory.MemoryStatus;
import com.solesonic.model.memory.UserMemory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The only unscoped reads of {@code user_memory}, kept apart from {@link UserMemoryRepository} so
 * that one's rule — every method scoped by {@code userId} — stays true. Only
 * {@code MemoryAdminService}, behind the {@code izzy-bot-admin} group, may use this, apart from
 * {@link #findUserIdsByOriginAndStatusIn}: owner ids only, for the retention sweep to visit one user
 * at a time through the scoped repository.
 */
public interface UserMemoryAdminRepository extends Repository<UserMemory, UUID> {

    @Query("""
            select distinct memory.userId
              from UserMemory memory
             where memory.origin = :origin
               and memory.status in :statuses
           """)
    List<UUID> findUserIdsByOriginAndStatusIn(MemoryOrigin origin, Collection<MemoryStatus> statuses);

    Optional<UserMemory> findById(UUID id);

    Page<UserMemory> findByStatusInAndKindIn(Collection<MemoryStatus> statuses, Collection<MemoryKind> kinds, Pageable pageable);

    Page<UserMemory> findByUserIdAndStatusInAndKindIn(UUID userId,
                                                      Collection<MemoryStatus> statuses,
                                                      Collection<MemoryKind> kinds,
                                                      Pageable pageable);

    /**
     * Memories in any of {@code paths}, each once however many of them it is in.
     */
    @Query("""
            select memory
              from UserMemory memory
             where memory.status in :statuses
               and memory.kind in :kinds
               and exists (select category
                             from UserMemoryCategory category
                            where category.memoryId = memory.id
                              and category.path in :paths)
           """)
    Page<UserMemory> findInCategories(Collection<String> paths,
                                      Collection<MemoryStatus> statuses,
                                      Collection<MemoryKind> kinds,
                                      Pageable pageable);

    @Query("""
            select memory
              from UserMemory memory
             where memory.userId = :userId
               and memory.status in :statuses
               and memory.kind in :kinds
               and exists (select category
                             from UserMemoryCategory category
                            where category.memoryId = memory.id
                              and category.path in :paths)
           """)
    Page<UserMemory> findByUserIdInCategories(UUID userId,
                                              Collection<String> paths,
                                              Collection<MemoryStatus> statuses,
                                              Collection<MemoryKind> kinds,
                                              Pageable pageable);
}
