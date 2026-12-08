package com.solesonic.repository.media;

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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.solesonic.model.media.MediaShare;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Media shares against a real Postgres built by the full Flyway history: the mapping, that a share opens
 * for its owner and recipient only, and that deleting the shared image or video removes its shares.
 * <p>
 * Skipped where Docker is unavailable.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers(disabledWithoutDocker = true)
class MediaShareRepositoryTest {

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
    private MediaShareRepository mediaShareRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final UUID owner = UUID.randomUUID();
    private final UUID recipient = UUID.randomUUID();
    private final UUID stranger = UUID.randomUUID();

    private UUID image() {
        UUID imageId = UUID.randomUUID();
        jdbcTemplate.update("""
                insert into public.generated_image (id, user_id, prompt, sha256, content_type, image_data, file_size_bytes, created)
                values (?, ?, 'a lighthouse', 'abc', 'image/png', ?, 3, now())
                """, imageId, owner, new byte[]{1, 2, 3});
        return imageId;
    }

    private UUID video() {
        UUID videoId = UUID.randomUUID();
        jdbcTemplate.update("""
                insert into public.generated_video (id, user_id, prompt, model, provider_video_id, status, seconds, size, created)
                values (?, ?, 'waves', 'solesonic-video', 'provider-1', 'completed', 5, '1280x720', now())
                """, videoId, owner);
        return videoId;
    }

    private MediaShare share(UUID imageId, UUID videoId) {
        MediaShare mediaShare = new MediaShare();
        mediaShare.setId(UUID.randomUUID());
        mediaShare.setGeneratedImageId(imageId);
        mediaShare.setGeneratedVideoId(videoId);
        mediaShare.setOwnerUserId(owner);
        mediaShare.setRecipientUserId(recipient);
        mediaShare.setCreated(ZonedDateTime.now().truncatedTo(ChronoUnit.MICROS));
        return mediaShareRepository.saveAndFlush(mediaShare);
    }

    @Test
    void test_a_share_opens_for_its_owner_and_recipient_only() {
        MediaShare mediaShare = share(image(), null);

        assertThat(mediaShareRepository.findViewable(mediaShare.getId(), owner)).isPresent();
        assertThat(mediaShareRepository.findViewable(mediaShare.getId(), recipient)).isPresent();
        assertThat(mediaShareRepository.findViewable(mediaShare.getId(), stranger)).isEmpty();
        assertThat(mediaShareRepository.findByIdAndOwnerUserId(mediaShare.getId(), recipient)).isEmpty();
    }

    @Test
    void test_shares_are_found_by_item_and_recipient() {
        UUID imageId = image();
        UUID videoId = video();
        MediaShare imageShare = share(imageId, null);
        MediaShare videoShare = share(null, videoId);

        assertThat(mediaShareRepository.findByGeneratedImageIdAndRecipientUserId(imageId, recipient))
                .hasValueSatisfying(found -> assertThat(found.getId()).isEqualTo(imageShare.getId()));
        assertThat(mediaShareRepository.findByGeneratedVideoIdAndRecipientUserId(videoId, recipient))
                .hasValueSatisfying(found -> assertThat(found.getId()).isEqualTo(videoShare.getId()));
        assertThat(mediaShareRepository.findByGeneratedImageIdAndOwnerUserIdOrderByCreatedDesc(imageId, owner)).hasSize(1);
        assertThat(mediaShareRepository.findByGeneratedImageIdAndOwnerUserIdOrderByCreatedDesc(imageId, stranger)).isEmpty();
    }

    @Test
    void test_the_same_item_cannot_be_shared_twice_with_one_person() {
        UUID imageId = image();
        share(imageId, null);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> share(imageId, null))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test
    void test_a_share_names_exactly_one_item() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> share(image(), video()))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test
    void test_deleting_the_item_removes_its_shares() {
        UUID imageId = image();
        UUID videoId = video();
        MediaShare imageShare = share(imageId, null);
        MediaShare videoShare = share(null, videoId);

        jdbcTemplate.update("delete from public.generated_image where id = ?", imageId);
        jdbcTemplate.update("delete from public.generated_video where id = ?", videoId);

        assertThat(mediaShareRepository.findById(imageShare.getId())).isEmpty();
        assertThat(mediaShareRepository.findById(videoShare.getId())).isEmpty();
    }
}
