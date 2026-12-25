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
import java.sql.SQLException;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runs {@code V3_56} against a real Postgres that already holds a user's preferences.
 * <p>
 * Skipped, not failed, where Docker is unavailable.
 */
@Testcontainers(disabledWithoutDocker = true)
class V3_56SpeechPreferencesMigrationTest {

    private static final String CREATE_USER_PREFERENCES = "/db/migration/V1_4__initialize_user_preferences.sql";
    private static final String MIGRATION = "/db/migration/V3_56__add_speech_to_user_preferences.sql";

    @Container
    @SuppressWarnings("resource")
    private static final GenericContainer<?> POSTGRES = new GenericContainer<>("pgvector/pgvector:0.8.0-pg17")
            .withEnv("POSTGRES_USER", "test")
            .withEnv("POSTGRES_PASSWORD", "test")
            .withEnv("POSTGRES_DB", "test")
            .withExposedPorts(5432)
            .waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*\\n", 2));

    @Test
    void test_existing_preferences_get_the_defaults_and_the_speed_is_bounded() throws Exception {
        String url = "jdbc:postgresql://%s:%d/test".formatted(POSTGRES.getHost(), POSTGRES.getMappedPort(5432));

        try (Connection connection = DriverManager.getConnection(url, "test", "test");
             Statement statement = connection.createStatement()) {
            statement.execute(sql(CREATE_USER_PREFERENCES).replace("${DB_OWNER}", "test"));
            statement.execute("insert into public.user_preferences (user_id) values (gen_random_uuid())");

            statement.execute(sql(MIGRATION));

            try (ResultSet resultSet = statement.executeQuery("select auto_speak, speech_speed from public.user_preferences")) {
                assertThat(resultSet.next()).isTrue();
                assertThat(resultSet.getBoolean(1)).isFalse();
                assertThat(resultSet.getDouble(2)).isEqualTo(0.9);
                assertThat(resultSet.next()).isFalse();
            }

            statement.execute("update public.user_preferences set speech_speed = 0.5");
            statement.execute("update public.user_preferences set speech_speed = 1.5");

            assertThatThrownBy(() -> statement.execute("update public.user_preferences set speech_speed = 1.55"))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> statement.execute("update public.user_preferences set speech_speed = 0.45"))
                    .isInstanceOf(SQLException.class);
        }
    }

    private String sql(String resource) throws IOException {
        try (InputStream inputStream = getClass().getResourceAsStream(resource)) {
            assertThat(inputStream).as(resource).isNotNull();
            return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
