package com.solesonic.db;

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
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs {@code V3_55} against a real Postgres that already holds a message.
 * <p>
 * Skipped, not failed, where Docker is unavailable.
 */
@Testcontainers(disabledWithoutDocker = true)
class V3_55ChatMessageTraceIdMigrationTest {

    private static final String CREATE_CHAT_MESSAGE = "/db/migration/V1_7__initialize_chat_message.sql";
    private static final String MIGRATION = "/db/migration/V3_55__add_trace_id_to_chat_message.sql";

    @Container
    @SuppressWarnings("resource")
    private static final GenericContainer<?> POSTGRES = new GenericContainer<>("pgvector/pgvector:0.8.0-pg17")
            .withEnv("POSTGRES_USER", "test")
            .withEnv("POSTGRES_PASSWORD", "test")
            .withEnv("POSTGRES_DB", "test")
            .withExposedPorts(5432)
            .waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*\\n", 2));

    @Test
    void test_a_message_saved_before_the_migration_stays_and_has_no_trace_id() throws Exception {
        String url = "jdbc:postgresql://%s:%d/test".formatted(POSTGRES.getHost(), POSTGRES.getMappedPort(5432));

        try (Connection connection = DriverManager.getConnection(url, "test", "test");
             Statement statement = connection.createStatement()) {
            statement.execute(sql(CREATE_CHAT_MESSAGE).replace("${DB_OWNER}", "test"));
            statement.execute("""
                    insert into public.chat_message (id, chat_id, message, message_type, timestamp)
                    values (gen_random_uuid(), gen_random_uuid(), 'hi there', 'ASSISTANT', now())
                    """);

            statement.execute(sql(MIGRATION));

            try (ResultSet resultSet = statement.executeQuery("select message, trace_id from public.chat_message")) {
                assertThat(resultSet.next()).isTrue();
                assertThat(resultSet.getString(1)).isEqualTo("hi there");
                assertThat(resultSet.getString(2)).isNull();
                assertThat(resultSet.next()).isFalse();
            }
        }
    }

    private String sql(String resource) throws IOException {
        try (InputStream inputStream = getClass().getResourceAsStream(resource)) {
            assertThat(inputStream).as(resource).isNotNull();
            return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
