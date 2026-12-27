package com.solesonic.repository.model3d;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Bean;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.security.crypto.encrypt.BytesEncryptor;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.solesonic.model.model3d.Generated3dModel;
import com.solesonic.model.model3d.Model3dKind;
import com.solesonic.model.model3d.Model3dStatus;
import java.time.ZonedDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 3D models against a real Postgres built by the full Flyway history: the mapping, the constraints and the queries.
 * <p>
 * Skipped where Docker is unavailable.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers(disabledWithoutDocker = true)
class Generated3dModelRepositoryTest {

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
     * The slice's own configuration, used instead of {@code SolesonicLlmAPI}: the application class
     * carries {@code @EnableRedisRepositories} and friends, which would drag Redis into a JPA test.
     * The JPA attribute converters for encrypted columns still need the two beans below; nothing
     * here touches those columns.
     */
    @SpringBootConfiguration
    @EntityScan(basePackages = "com.solesonic.model")
    @EnableJpaRepositories(basePackages = "com.solesonic.repository")
    static class JpaSliceConfiguration {
        @Bean
        ObjectMapper objectMapper() {
            return JsonMapper.builder().build();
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
    private Generated3dModelRepository generated3dModelRepository;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private final UUID owner = UUID.randomUUID();
    private final UUID chatId = UUID.randomUUID();

    @Test
    void storesAModelAndFindsItByEveryQuery() {
        ZonedDateTime turnStarted = ZonedDateTime.now().minusSeconds(1);
        Generated3dModel queued = save(Model3dKind.SCULPT, Model3dStatus.QUEUED);
        Generated3dModel finished = save(Model3dKind.PART, Model3dStatus.COMPLETED);

        assertThat(generated3dModelRepository.findPending()).extracting(Generated3dModel::getId).containsExactly(queued.getId());
        assertThat(generated3dModelRepository.countPendingByUserId(owner)).isEqualTo(1);
        assertThat(generated3dModelRepository.countPendingByUserId(UUID.randomUUID())).isZero();
        assertThat(generated3dModelRepository.findByIdAndUserId(finished.getId(), UUID.randomUUID())).isEmpty();
        assertThat(generated3dModelRepository.findByIdAndUserId(finished.getId(), owner)).hasValueSatisfying(model -> {
            assertThat(model.getKind()).isEqualTo(Model3dKind.PART);
            assertThat(model.getHeightMm()).isEqualTo(5.5);
        });
        assertThat(generated3dModelRepository.findByChatIdSince(chatId, turnStarted)).hasSize(2);
        assertThat(generated3dModelRepository.findBoundByChatId(chatId)).isEmpty();

        UUID messageId = UUID.randomUUID();
        assertThat(transactionTemplate.<Integer>execute(_ -> generated3dModelRepository.bind(chatId, messageId))).isEqualTo(2);
        assertThat(generated3dModelRepository.findBoundByChatId(chatId)).hasSize(2);
        assertThat(generated3dModelRepository.findByChatMessageId(messageId)).hasSize(2);
        assertThat(transactionTemplate.<Integer>execute(_ -> generated3dModelRepository.bind(chatId, UUID.randomUUID()))).isZero();
    }

    private Generated3dModel save(Model3dKind kind, Model3dStatus status) {
        Generated3dModel model = new Generated3dModel();
        model.setUserId(owner);
        model.setChatId(chatId);
        model.setKind(kind);
        model.setPrompt("a plate");
        model.setProviderModelId(UUID.randomUUID());
        model.setStatus(status);
        model.setHeightMm(5.5);
        model.setCreated(ZonedDateTime.now());
        return generated3dModelRepository.save(model);
    }
}
