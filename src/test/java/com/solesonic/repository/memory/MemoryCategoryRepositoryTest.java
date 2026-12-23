package com.solesonic.repository.memory;

import com.solesonic.model.memory.MemoryCategorySummary;
import com.solesonic.model.memory.MemoryKind;
import com.solesonic.model.memory.MemoryStatus;
import com.solesonic.model.memory.UserMemory;
import com.solesonic.repository.memory.MemoryCategoryRepository.UncategorisedMemory;
import com.solesonic.service.memory.MemoryCategoryAdminService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.encrypt.BytesEncryptor;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Categories against a real Postgres built by the full Flyway history: which memories are picked, that
 * a rename or merge moves exactly one group, and the group filter of the admin listing.
 * <p>
 * Skipped where Docker is unavailable.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers(disabledWithoutDocker = true)
class MemoryCategoryRepositoryTest {
    private static final int MAX_ATTEMPTS = 3;
    private static final Set<MemoryStatus> ANY_STATUS = EnumSet.allOf(MemoryStatus.class);
    private static final Set<MemoryKind> ANY_KIND = EnumSet.allOf(MemoryKind.class);

    @Container
    @SuppressWarnings("resource")
    private static final GenericContainer<?> POSTGRES = new GenericContainer<>("pgvector/pgvector:0.8.0-pg17")
            .withEnv("POSTGRES_USER", "test")
            .withEnv("POSTGRES_PASSWORD", "test")
            .withEnv("POSTGRES_DB", "test")
            .withExposedPorts(5432)
            // What the database is provisioned with outside Flyway (see src/test/resources/init_schema.sql).
            .withCopyToContainer(Transferable.of("""
                    create extension if not exists "uuid-ossp";
                    create extension if not exists vector;
                    create extension if not exists hstore;
                    """), "/docker-entrypoint-initdb.d/00-extensions.sql")
            .waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*\\n", 2));

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () ->
                "jdbc:postgresql://%s:%d/test".formatted(POSTGRES.getHost(), POSTGRES.getMappedPort(5432)));
        registry.add("spring.datasource.username", () -> "test");
        registry.add("spring.datasource.password", () -> "test");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.flyway.placeholders.DB_OWNER", () -> "test");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
    }

    /**
     * As in {@code MediaShareRepositoryTest}: the slice's own configuration, so the application class
     * does not drag Redis into a JPA test.
     */
    @SpringBootConfiguration
    @EntityScan(basePackages = "com.solesonic.model")
    @EnableJpaRepositories(basePackages = "com.solesonic.repository")
    @Import({MemoryCategoryRepository.class, MemoryCategoryAdminService.class})
    static class JpaSliceConfiguration {
        @Bean
        ObjectMapper objectMapper() {
            return JsonMapper.builder().build();
        }

        @Bean
        JdbcClient jdbcClient(JdbcTemplate jdbcTemplate) {
            return JdbcClient.create(jdbcTemplate);
        }

        @Bean
        BytesEncryptor bytesEncryptor() {
            return new BytesEncryptor() {
                @Override
                public byte[] encrypt(byte[] bytes) {
                    return bytes;
                }

                @Override
                public byte[] decrypt(byte[] bytes) {
                    return bytes;
                }
            };
        }
    }

    @Autowired
    private MemoryCategoryRepository memoryCategoryRepository;

    @Autowired
    private MemoryCategoryAdminService memoryCategoryAdminService;

    @Autowired
    private UserMemoryAdminRepository userMemoryAdminRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final UUID owner = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        jdbcTemplate.update("delete from public.user_memory");
        jdbcTemplate.update("delete from public.memory_category");
        jdbcTemplate.update("delete from public.user_llm_key");
        modelKey(owner);
        modelKey(other);
    }

    private void modelKey(UUID userId) {
        jdbcTemplate.update("""
                insert into public.user_llm_key (user_id, api_key, key_hint, created, updated, updated_by)
                values (?, ?, 'hint', now(), now(), ?)
                """, userId, new byte[]{1}, userId);
    }

    private UUID memory(UUID userId, MemoryKind kind, MemoryStatus status, String content, String... paths) {
        UUID memoryId = UUID.randomUUID();

        jdbcTemplate.update("""
                insert into public.user_memory (id, user_id, kind, origin, status, content, confidence, created, updated, last_confirmed)
                values (?, ?, ?, 'AUTHORED', ?, ?, 1.0, now(), now(), now())
                """, memoryId, userId, kind.name(), status.name(), content);

        Arrays.stream(paths).forEach(path -> jdbcTemplate.update(
                "insert into public.user_memory_category (memory_id, user_id, path) values (?, ?, ?)", memoryId, userId, path));

        return memoryId;
    }

    private UUID fact(UUID userId, String... paths) {
        return memory(userId, MemoryKind.FACT, MemoryStatus.ACTIVE, "A fact", paths);
    }

    private List<String> paths(UUID memoryId) {
        return jdbcTemplate.queryForList("select path from public.user_memory_category where memory_id = ? order by path collate \"C\"",
                String.class, memoryId);
    }

    private List<UUID> picked() {
        return memoryCategoryRepository.findUncategorised(20, MAX_ATTEMPTS).stream().map(UncategorisedMemory::id).toList();
    }

    private UncategorisedMemory pick(UUID memoryId) {
        return memoryCategoryRepository.findUncategorised(20, MAX_ATTEMPTS).stream()
                .filter(memory -> memory.id().equals(memoryId))
                .findFirst()
                .orElseThrow();
    }

    private static void assertRefused(HttpStatus status, org.assertj.core.api.ThrowableAssert.ThrowingCallable change) {
        assertThatThrownBy(change).isInstanceOfSatisfying(ResponseStatusException.class,
                exception -> assertThat(exception.getStatusCode()).isEqualTo(status));
    }

    @Test
    void picksLiveMemoriesOfUsersWithAModelKey() {
        UUID keyless = UUID.randomUUID();
        UUID active = fact(owner);
        UUID pending = memory(owner, MemoryKind.PREFERENCE, MemoryStatus.PENDING, "A preference");
        memory(owner, MemoryKind.FACT, MemoryStatus.SUPERSEDED, "An old fact");
        fact(keyless);

        assertThat(picked()).containsExactlyInAnyOrder(active, pending);
        assertThat(pick(pending)).isEqualTo(new UncategorisedMemory(pending, owner, MemoryKind.PREFERENCE, "A preference"));
    }

    @Test
    void aCategorisedMemoryIsPickedAgainOnlyWhenItsTextChanges() {
        UUID memoryId = fact(owner, "old");

        assertThat(memoryCategoryRepository.save(pick(memoryId), List.of("tv", "work"))).isTrue();
        assertThat(paths(memoryId)).containsExactly("tv", "work");
        assertThat(picked()).isEmpty();

        jdbcTemplate.update("update public.user_memory set kind = 'PREFERENCE' where id = ?", memoryId);
        assertThat(picked()).isEmpty();

        jdbcTemplate.update("update public.user_memory set content = 'Changed' where id = ?", memoryId);
        assertThat(picked()).containsExactly(memoryId);
    }

    @Test
    void doesNotSaveCategoriesForTextThatChangedMeanwhile() {
        UUID memoryId = fact(owner, "old");
        UncategorisedMemory read = pick(memoryId);

        jdbcTemplate.update("update public.user_memory set content = 'Changed' where id = ?", memoryId);

        assertThat(memoryCategoryRepository.save(read, List.of("tv"))).isFalse();
        assertThat(paths(memoryId)).containsExactly("old");
        assertThat(picked()).containsExactly(memoryId);
    }

    @Test
    void givesUpAtTheAttemptLimitUntilTheTextChanges() {
        UUID memoryId = fact(owner);

        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            memoryCategoryRepository.recordFailure(List.of(pick(memoryId)));
        }

        assertThat(picked()).isEmpty();

        jdbcTemplate.update("update public.user_memory set content = 'Changed' where id = ?", memoryId);
        assertThat(picked()).containsExactly(memoryId);

        memoryCategoryRepository.recordFailure(List.of(pick(memoryId)));
        assertThat(picked()).as("attempts on the older text do not count").containsExactly(memoryId);
    }

    @Test
    void picksTheFewestAttemptsFirst() {
        UUID failed = fact(owner);
        memoryCategoryRepository.recordFailure(List.of(pick(failed)));
        UUID fresh = fact(other);

        assertThat(picked()).containsExactly(fresh, failed);
    }

    @Test
    void readsPathsPerUser() {
        UUID mine = fact(owner, "tv", "work");
        UUID theirs = fact(other, "health");
        memoryCategoryAdminService.add("shared");

        assertThat(memoryCategoryRepository.findUserPaths(owner)).containsExactly("tv", "work");
        assertThat(memoryCategoryRepository.findAdminPaths()).containsExactly("shared");
        assertThat(memoryCategoryRepository.findPathsByMemoryId(owner, Set.of(mine, theirs)))
                .isEqualTo(Map.of(mine, List.of("tv", "work")));
        assertThat(memoryCategoryRepository.findPathsByMemoryId(owner, Set.of())).isEmpty();
    }

    @Test
    void listsUsedAndUnusedCategoriesByPath() {
        fact(owner, "tv", "food");
        memory(other, MemoryKind.PREFERENCE, MemoryStatus.ACTIVE, "A preference", "tv");
        memoryCategoryAdminService.add("Fact.Zoo");

        assertThat(memoryCategoryAdminService.list()).containsExactly(
                new MemoryCategorySummary("food", EnumSet.of(MemoryKind.FACT), false),
                new MemoryCategorySummary("tv", EnumSet.of(MemoryKind.FACT, MemoryKind.PREFERENCE), false),
                new MemoryCategorySummary("zoo", Set.of(), true));
    }

    @Test
    void refusesToAddWhatExistsAsACategoryOrAGroup() {
        fact(owner, "tv.favorites");
        memoryCategoryAdminService.add("work");

        assertRefused(HttpStatus.CONFLICT, () -> memoryCategoryAdminService.add("tv.favorites"));
        assertRefused(HttpStatus.CONFLICT, () -> memoryCategoryAdminService.add("fact.TV"));
        assertRefused(HttpStatus.CONFLICT, () -> memoryCategoryAdminService.add("Work"));

        assertThat(memoryCategoryRepository.findAdminPaths()).containsExactly("work");
    }

    @Test
    void renamesAGroupForEveryUserAndNothingElse() {
        UUID mine = fact(owner, "tv", "tv.favorites", "tvs");
        UUID superseded = memory(other, MemoryKind.INSTRUCTION, MemoryStatus.SUPERSEDED, "An old one", "tv.favorites");
        memoryCategoryAdminService.add("tv.unused");
        List<Map<String, Object>> before = jdbcTemplate.queryForList("select * from public.user_memory order by id");

        assertThat(memoryCategoryAdminService.rename("tv", "media.television")).isEqualTo(2);

        assertThat(paths(mine)).containsExactly("media.television", "media.television.favorites", "tvs");
        assertThat(paths(superseded)).containsExactly("media.television.favorites");
        assertThat(memoryCategoryRepository.findAdminPaths()).containsExactly("media.television.unused");
        assertThat(jdbcTemplate.queryForList("select * from public.user_memory order by id")).isEqualTo(before);
    }

    @Test
    void refusesToRenameOntoAnExistingCategoryOrGroup() {
        UUID memoryId = fact(owner, "tv", "media.films");

        assertRefused(HttpStatus.CONFLICT, () -> memoryCategoryAdminService.rename("tv", "media"));

        assertThat(paths(memoryId)).containsExactly("media.films", "tv");
    }

    @Test
    void mergesWithoutDuplicates() {
        UUID both = fact(owner, "television", "television.favorites", "tv", "tv.favorites", "tv.news");
        UUID one = fact(other, "tv");

        assertThat(memoryCategoryAdminService.merge("tv", "television")).isEqualTo(2);

        assertThat(paths(both)).containsExactly("television", "television.favorites", "television.news");
        assertThat(paths(one)).containsExactly("television");
    }

    /**
     * {@code a.a.a} moves to {@code a.a}, which is itself under the group being merged away, so moving
     * before deleting would lose it.
     */
    @Test
    void mergesACategoryIntoItsOwnParent() {
        UUID memoryId = fact(owner, "a.a", "a.a.a", "a.a.b");

        memoryCategoryAdminService.merge("a.a", "a");

        assertThat(paths(memoryId)).containsExactly("a", "a.a", "a.b");
    }

    /**
     * A name that came from someone's memories is not offered to everyone because an administrator's
     * category was merged into it.
     */
    @Test
    void aMergePassesTheAdminMarkOnlyToAnAdminCategory() {
        fact(owner, "model-made");
        memoryCategoryAdminService.add("first");
        memoryCategoryAdminService.add("first.child");
        memoryCategoryAdminService.add("second");

        memoryCategoryAdminService.merge("first", "second");
        assertThat(memoryCategoryRepository.findAdminPaths()).containsExactly("second", "second.child");

        memoryCategoryAdminService.merge("second", "model-made");
        assertThat(memoryCategoryRepository.findAdminPaths()).isEmpty();
    }

    @Test
    void aMoveThatWouldBreakTheLimitsChangesNothing() {
        UUID memoryId = fact(owner, "tv", "tv.a.b.c", "x.y");

        assertRefused(HttpStatus.BAD_REQUEST, () -> memoryCategoryAdminService.rename("tv", "media.tv"));
        assertRefused(HttpStatus.BAD_REQUEST, () -> memoryCategoryAdminService.merge("tv", "x.y"));
        assertRefused(HttpStatus.BAD_REQUEST, () -> memoryCategoryAdminService.rename("tv", "fact"));

        assertThat(paths(memoryId)).containsExactly("tv", "tv.a.b.c", "x.y");
    }

    @Test
    void refusesUnknownCategories() {
        fact(owner, "tv");

        assertRefused(HttpStatus.NOT_FOUND, () -> memoryCategoryAdminService.rename("nope", "other"));
        assertRefused(HttpStatus.NOT_FOUND, () -> memoryCategoryAdminService.merge("nope", "tv"));
        assertRefused(HttpStatus.NOT_FOUND, () -> memoryCategoryAdminService.merge("tv", "nope"));
    }

    @Test
    void filtersTheListingByGroupUserStatusAndPage() {
        UUID several = fact(owner, "tv", "tv.favorites");
        UUID theirs = fact(other, "tv.news");
        UUID superseded = memory(owner, MemoryKind.FACT, MemoryStatus.SUPERSEDED, "An old one", "tv");
        fact(owner, "tvs");

        List<String> tv = memoryCategoryRepository.findPathsIn(List.of("tv"));
        PageRequest firstPage = PageRequest.of(0, 2, Sort.by(Sort.Direction.ASC, "created").and(Sort.by("id")));

        assertThat(tv).containsExactlyInAnyOrder("tv", "tv.favorites", "tv.news");

        Page<UserMemory> everyone = userMemoryAdminRepository.findInCategories(tv, ANY_STATUS, ANY_KIND, firstPage);
        assertThat(everyone.getTotalElements()).as("each memory once").isEqualTo(3);
        assertThat(everyone.getContent()).extracting(UserMemory::getId).containsExactly(several, theirs);

        assertThat(userMemoryAdminRepository.findInCategories(tv, ANY_STATUS, ANY_KIND, firstPage.next()).getContent())
                .extracting(UserMemory::getId).containsExactly(superseded);

        assertThat(userMemoryAdminRepository.findByUserIdInCategories(owner, tv, EnumSet.of(MemoryStatus.ACTIVE), ANY_KIND, firstPage).getContent())
                .extracting(UserMemory::getId).containsExactly(several);
        assertThat(userMemoryAdminRepository.findInCategories(tv, ANY_STATUS, EnumSet.of(MemoryKind.PREFERENCE), firstPage)).isEmpty();
    }
}
