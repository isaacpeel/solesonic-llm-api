package com.solesonic.db;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runs {@code V3_54} against a real Postgres that already holds a memory, on top of the {@code V3_34}
 * it alters.
 * <p>
 * Skipped, not failed, where Docker is unavailable.
 */
@Testcontainers(disabledWithoutDocker = true)
class V3_54MemoryCategoryMigrationTest {

    private static final String CREATE_MEMORY = "/db/migration/V3_34__initialize_user_memory.sql";
    private static final String MIGRATION = "/db/migration/V3_54__create_memory_category.sql";

    @Container
    @SuppressWarnings("resource")
    private static final GenericContainer<?> POSTGRES = new GenericContainer<>("pgvector/pgvector:0.8.0-pg17")
            .withEnv("POSTGRES_USER", "test")
            .withEnv("POSTGRES_PASSWORD", "test")
            .withEnv("POSTGRES_DB", "test")
            .withExposedPorts(5432)
            .waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*\\n", 2));

    private final UUID userId = UUID.randomUUID();
    private final UUID memoryId = UUID.randomUUID();

    private Connection connection;

    @BeforeEach
    void beforeEach() throws Exception {
        String url = "jdbc:postgresql://%s:%d/test".formatted(POSTGRES.getHost(), POSTGRES.getMappedPort(5432));

        connection = DriverManager.getConnection(url, "test", "test");

        execute("drop schema public cascade; create schema public;");
        run(CREATE_MEMORY);
        execute("""
                insert into public.user_memory (id, user_id, kind, origin, status, content, confidence, created, updated, last_confirmed)
                values ('%s', '%s', 'FACT', 'AUTHORED', 'ACTIVE', 'Likes Severance', 1.0, now(), now(), now())
                """.formatted(memoryId, userId));
        run(MIGRATION);
    }

    @AfterEach
    void afterEach() throws SQLException {
        connection.close();
    }

    @Test
    void test_an_existing_memory_is_left_waiting_for_categories() throws Exception {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("select category_hash, category_attempts, category_attempt_hash from public.user_memory")) {
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1)).isNull();
            assertThat(resultSet.getInt(2)).isZero();
            assertThat(resultSet.getString(3)).isNull();
        }
    }

    @Test
    void test_deleting_a_memory_deletes_its_categories() throws Exception {
        categorise(userId, "tv");
        categorise(userId, "tv.favorites");
        assertThat(categories()).isEqualTo(2);

        execute("delete from public.user_memory");

        assertThat(categories()).isZero();
    }

    @Test
    void test_a_category_cannot_name_another_user() {
        assertThatThrownBy(() -> categorise(UUID.randomUUID(), "tv")).isInstanceOf(SQLException.class);
    }

    @Test
    void test_a_memory_holds_a_category_once() throws Exception {
        categorise(userId, "tv");

        assertThatThrownBy(() -> categorise(userId, "tv")).isInstanceOf(SQLException.class);
    }

    private void categorise(UUID ownerId, String path) throws SQLException {
        execute("insert into public.user_memory_category (memory_id, user_id, path) values ('%s', '%s', '%s')"
                .formatted(memoryId, ownerId, path));
    }

    private int categories() throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("select count(*) from public.user_memory_category")) {
            resultSet.next();
            return resultSet.getInt(1);
        }
    }

    private void execute(String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private void run(String resource) throws IOException, SQLException {
        String sql;

        try (InputStream inputStream = getClass().getResourceAsStream(resource)) {
            assertThat(inputStream).as(resource).isNotNull();
            sql = new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
        }

        execute(sql.replace("${DB_OWNER}", "test"));
    }
}
