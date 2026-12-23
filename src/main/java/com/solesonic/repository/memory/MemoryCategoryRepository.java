package com.solesonic.repository.memory;

import com.solesonic.model.memory.MemoryCategorySummary;
import com.solesonic.model.memory.MemoryKind;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The categories of memories, and the {@code category_*} columns of {@code user_memory}, which
 * {@link com.solesonic.model.memory.UserMemory} deliberately does not map, for the reason
 * {@link MemoryEmbeddingRepository} gives.
 * <p>
 * Reads for a user or for a prompt are scoped by {@code userId}. The unscoped ones — {@link #findAll},
 * {@link #findPathsIn}, {@link #exists} and {@link #removeGroup} — are for {@code MemoryAdminService}
 * and {@code MemoryCategoryAdminService} only, behind the {@code izzy-bot-admin} group.
 */
@Repository
public class MemoryCategoryRepository {
    private static final String IN_GROUP = "(path = :group or path like :under)";

    private final JdbcClient jdbcClient;

    public MemoryCategoryRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public record UncategorisedMemory(UUID id, UUID userId, MemoryKind kind, String content) {
    }

    public record StoredCategory(UUID memoryId, UUID userId, String path) {
    }

    private record CategoryKind(String path, MemoryKind kind) {
    }

    /**
     * Live memories with no categories for their current text and fewer than {@code maxAttempts}
     * failures on it, fewest failures first so one that keeps failing holds nothing up. Only of users
     * who have a model key, since the call is made on it.
     */
    public List<UncategorisedMemory> findUncategorised(int limit, int maxAttempts) {
        return jdbcClient.sql("""
                        select id, user_id, kind, content
                          from user_memory
                         where status in ('ACTIVE', 'PENDING')
                           and category_hash is distinct from md5(content)
                           and (category_attempt_hash is distinct from md5(content) or category_attempts < :maxAttempts)
                           and exists (select 1 from user_llm_key llm_key where llm_key.user_id = user_memory.user_id)
                         order by case when category_attempt_hash = md5(content) then category_attempts else 0 end,
                                  updated
                         limit :limit
                        """)
                .param("maxAttempts", maxAttempts)
                .param("limit", limit)
                .query(UncategorisedMemory.class)
                .list();
    }

    /**
     * Replaces a memory's categories, only if its text is still what was categorised, so an edit made
     * during the model call is left to be categorised again.
     *
     * @return false when the memory changed or went meanwhile
     */
    @Transactional
    public boolean save(UncategorisedMemory memory, Collection<String> paths) {
        int updated = jdbcClient.sql("""
                        update user_memory
                           set category_hash = md5(content),
                               category_attempts = 0,
                               category_attempt_hash = null
                         where id = :id
                           and user_id = :userId
                           and content = :content
                        """)
                .param("id", memory.id())
                .param("userId", memory.userId())
                .param("content", memory.content())
                .update();

        if (updated == 0) {
            return false;
        }

        jdbcClient.sql("delete from user_memory_category where memory_id = :id and user_id = :userId")
                .param("id", memory.id())
                .param("userId", memory.userId())
                .update();

        paths.forEach(path -> insert(new StoredCategory(memory.id(), memory.userId(), path)));

        return true;
    }

    /**
     * Counts one failure for each memory whose text is still what was tried. Failures on older text
     * are forgotten.
     */
    @Transactional
    public void recordFailure(Collection<UncategorisedMemory> memories) {
        for (UncategorisedMemory memory : memories) {
            jdbcClient.sql("""
                            update user_memory
                               set category_attempts = case when category_attempt_hash = md5(content)
                                                            then category_attempts + 1
                                                            else 1
                                                       end,
                                   category_attempt_hash = md5(content)
                             where id = :id
                               and user_id = :userId
                               and content = :content
                            """)
                    .param("id", memory.id())
                    .param("userId", memory.userId())
                    .param("content", memory.content())
                    .update();
        }
    }

    public List<String> findUserPaths(UUID userId) {
        return jdbcClient.sql("select distinct path from user_memory_category where user_id = :userId order by path")
                .param("userId", userId)
                .query(String.class)
                .list();
    }

    public List<String> findAdminPaths() {
        return jdbcClient.sql("select path from memory_category order by path")
                .query(String.class)
                .list();
    }

    /**
     * The paths of those of {@code memoryIds} that are the user's, by memory. A memory with none is
     * absent.
     */
    public Map<UUID, List<String>> findPathsByMemoryId(UUID userId, Collection<UUID> memoryIds) {
        if (memoryIds.isEmpty()) {
            return Map.of();
        }

        return jdbcClient.sql("""
                        select memory_id, user_id, path
                          from user_memory_category
                         where user_id = :userId
                           and memory_id in (:memoryIds)
                         order by path
                        """)
                .param("userId", userId)
                .param("memoryIds", memoryIds)
                .query(StoredCategory.class)
                .list()
                .stream()
                .collect(Collectors.groupingBy(StoredCategory::memoryId,
                        Collectors.mapping(StoredCategory::path, Collectors.toList())));
    }

    /**
     * Every category of every user's memories, superseded ones included, and every one an
     * administrator added, by path.
     */
    public List<MemoryCategorySummary> findAll() {
        Map<String, Set<MemoryKind>> kindsByPath = new TreeMap<>();
        Set<String> adminPaths = new HashSet<>(findAdminPaths());

        adminPaths.forEach(path -> kindsByPath.put(path, EnumSet.noneOf(MemoryKind.class)));

        jdbcClient.sql("""
                        select distinct category.path, memory.kind
                          from user_memory_category category
                          join user_memory memory on memory.id = category.memory_id
                        """)
                .query(CategoryKind.class)
                .list()
                .forEach(used -> kindsByPath.computeIfAbsent(used.path(), _ -> EnumSet.noneOf(MemoryKind.class)).add(used.kind()));

        return kindsByPath.entrySet()
                .stream()
                .map(entry -> new MemoryCategorySummary(entry.getKey(), entry.getValue(), adminPaths.contains(entry.getKey())))
                .toList();
    }

    /**
     * The paths in use that any of {@code groups} covers.
     */
    public List<String> findPathsIn(Collection<String> groups) {
        return groups.stream()
                .flatMap(group -> jdbcClient.sql("select distinct path from user_memory_category where " + IN_GROUP)
                        .param("group", group)
                        .param("under", under(group))
                        .query(String.class)
                        .list()
                        .stream())
                .distinct()
                .toList();
    }

    /**
     * Whether anything, a memory's category or an administrator's, is in the group.
     */
    public boolean exists(String group) {
        return jdbcClient.sql("select exists (select 1 from user_memory_category where " + IN_GROUP + ")"
                        + " or exists (select 1 from memory_category where " + IN_GROUP + ")")
                .param("group", group)
                .param("under", under(group))
                .query(Boolean.class)
                .single();
    }

    public boolean isAdminPath(String path) {
        return jdbcClient.sql("select exists (select 1 from memory_category where path = :path)")
                .param("path", path)
                .query(Boolean.class)
                .single();
    }

    /**
     * Makes administrators' changes wait for each other until the transaction ends, so what one was
     * checked against cannot be changed by another before it is written. Reads are not held up.
     */
    public void lockForChange() {
        jdbcClient.sql("lock table memory_category in share row exclusive mode").update();
    }

    public void addAdminPath(String path) {
        jdbcClient.sql("insert into memory_category (path, created) values (:path, now()) on conflict do nothing")
                .param("path", path)
                .update();
    }

    /**
     * Takes every memory out of the group.
     *
     * @return what was removed
     */
    public List<StoredCategory> removeGroup(String group) {
        return jdbcClient.sql("delete from user_memory_category where " + IN_GROUP + " returning memory_id, user_id, path")
                .param("group", group)
                .param("under", under(group))
                .query(StoredCategory.class)
                .list();
    }

    /**
     * @return the administrators' categories that were removed
     */
    public List<String> removeAdminGroup(String group) {
        return jdbcClient.sql("delete from memory_category where " + IN_GROUP + " returning path")
                .param("group", group)
                .param("under", under(group))
                .query(String.class)
                .list();
    }

    /**
     * Adds a category to a memory that does not have it already. Nothing happens if the memory has
     * been deleted meanwhile.
     */
    public void insert(StoredCategory category) {
        jdbcClient.sql("""
                        insert into user_memory_category (memory_id, user_id, path)
                        select id, user_id, :path
                          from user_memory
                         where id = :memoryId
                           and user_id = :userId
                           for key share
                        on conflict do nothing
                        """)
                .param("path", category.path())
                .param("memoryId", category.memoryId())
                .param("userId", category.userId())
                .update();
    }

    /**
     * A path holds only letters, digits, hyphens and dots, so there is nothing in it to escape.
     */
    private static String under(String group) {
        return group + ".%";
    }
}
