package com.solesonic.repository.interest;

import com.solesonic.model.interest.AgentType;
import com.solesonic.model.interest.InterestOffer;
import com.solesonic.model.interest.OfferChannel;
import com.solesonic.model.interest.OfferStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.security.crypto.encrypt.BytesEncryptor;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * In-chat offers against a real Postgres built by the full Flyway history (V3_53 included): the
 * channel columns, the one-offer-per-chat index, and the native sweeps that must leave a chat offer
 * with no source memory alone. A native statement is not checked by the compiler or by startup, so only
 * a database can prove it.
 * <p>
 * Skipped where Docker is unavailable.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers(disabledWithoutDocker = true)
class InterestOfferChatRepositoryTest {

    @Container
    @SuppressWarnings("resource")
    private static final GenericContainer<?> POSTGRES = new GenericContainer<>("pgvector/pgvector:0.8.0-pg17")
            .withEnv("POSTGRES_USER", "test")
            .withEnv("POSTGRES_PASSWORD", "test")
            .withEnv("POSTGRES_DB", "test")
            .withExposedPorts(5432)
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

    private static final ZonedDateTime NOW = ZonedDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);

    @Autowired
    private InterestOfferRepository interestOfferRepository;

    @Autowired
    private InterestScanRepository interestScanRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void aChatOfferWithNoMemoriesSurvivesTheOrphanSweepsAndADiscoveryOneDoesNot() {
        UUID userId = UUID.randomUUID();
        InterestOffer chatOffer = interestOfferRepository.save(chatOffer(userId, UUID.randomUUID(), OfferStatus.PENDING));
        UUID otherUser = UUID.randomUUID();
        InterestOffer discoveryOffer = interestOfferRepository.save(discoveryOffer(otherUser));

        inTransaction(() -> interestOfferRepository.withdrawOrphaned(userId, NOW));
        inTransaction(() -> interestOfferRepository.withdrawAllOrphaned(NOW));

        assertThat(status(chatOffer)).isEqualTo(OfferStatus.PENDING);
        assertThat(status(discoveryOffer)).isEqualTo(OfferStatus.WITHDRAWN);
    }

    @Test
    void aChatIsAskedOnceWhateverBecameOfItsOffer() {
        UUID userId = UUID.randomUUID();
        UUID chatId = UUID.randomUUID();
        interestOfferRepository.save(chatOffer(userId, chatId, OfferStatus.DECLINED));

        assertThat(interestOfferRepository.existsByChatIdAndUserId(chatId, userId)).isTrue();
        assertThat(interestOfferRepository.existsByChatIdAndUserId(chatId, UUID.randomUUID())).isFalse();
        assertThatThrownBy(() -> interestOfferRepository.saveAndFlush(chatOffer(userId, chatId, OfferStatus.PENDING)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void deletingTheChatOrAQuotedMessageWithdrawsThePendingOffer() {
        UUID userId = UUID.randomUUID();
        UUID chatId = UUID.randomUUID();
        InterestOffer byChat = interestOfferRepository.save(chatOffer(userId, chatId, OfferStatus.PENDING));

        assertThat(inTransaction(() -> interestOfferRepository.withdrawForChat(UUID.randomUUID(), chatId, NOW))).isZero();
        assertThat(inTransaction(() -> interestOfferRepository.withdrawForChat(userId, chatId, NOW))).isEqualTo(1);
        assertThat(status(byChat)).isEqualTo(OfferStatus.WITHDRAWN);

        UUID otherUser = UUID.randomUUID();
        InterestOffer byMessage = interestOfferRepository.save(chatOffer(otherUser, UUID.randomUUID(), OfferStatus.PENDING));
        UUID quoted = byMessage.getSourceMessageIds().getFirst();

        assertThat(inTransaction(() -> interestOfferRepository.withdrawForMessage(otherUser, UUID.randomUUID(), NOW))).isZero();
        assertThat(inTransaction(() -> interestOfferRepository.withdrawForMessage(otherUser, quoted, NOW))).isEqualTo(1);
        assertThat(status(byMessage)).isEqualTo(OfferStatus.WITHDRAWN);
    }

    @Test
    void thePendingOfferOfAChatIsFoundUntilItLapses() {
        UUID userId = UUID.randomUUID();
        UUID chatId = UUID.randomUUID();
        interestOfferRepository.save(chatOffer(userId, chatId, OfferStatus.PENDING));

        assertThat(interestOfferRepository.findFirstByChatIdAndUserIdAndStatusAndExpiresAfter(chatId, userId, OfferStatus.PENDING, NOW))
                .hasValueSatisfying(offer -> assertThat(offer.getChannel()).isEqualTo(OfferChannel.CHAT));
        assertThat(interestOfferRepository.findFirstByChatIdAndUserIdAndStatusAndExpiresAfter(chatId, userId, OfferStatus.PENDING,
                NOW.plusDays(4))).isEmpty();
    }

    @Test
    void recentAnswersComeNewestFirstAndWithdrawalsAreNotAnswers() {
        UUID userId = UUID.randomUUID();
        save(userId, OfferStatus.ACCEPTED, NOW.minusDays(30));
        save(userId, OfferStatus.DECLINED, NOW.minusDays(10));
        save(userId, OfferStatus.WITHDRAWN, NOW.minusDays(5));
        save(userId, OfferStatus.EXPIRED, NOW.minusDays(1));

        List<InterestOffer> answers = interestOfferRepository.findByUserIdAndStatusInAndDecidedIsNotNullOrderByDecidedDesc(userId,
                EnumSet.of(OfferStatus.ACCEPTED, OfferStatus.DECLINED, OfferStatus.EXPIRED), Limit.of(3));

        assertThat(answers).extracting(InterestOffer::getStatus)
                .containsExactly(OfferStatus.EXPIRED, OfferStatus.DECLINED, OfferStatus.ACCEPTED);
    }

    @Test
    void aUserGetsOneScanRowWhoseLastOfferIsReadable() {
        UUID userId = UUID.randomUUID();

        assertThat(interestScanRepository.findLastOffered(userId)).isEmpty();

        inTransaction(() -> interestScanRepository.insertIfMissing(userId));
        inTransaction(() -> interestScanRepository.insertIfMissing(userId));

        assertThat(interestScanRepository.findById(userId)).isPresent();
        assertThat(interestScanRepository.findLastOffered(userId)).isEmpty();

        inTransaction(() -> {
            interestScanRepository.lockByUserId(userId).orElseThrow().setLastOffered(NOW);
            return 0;
        });

        assertThat(interestScanRepository.findLastOffered(userId))
                .hasValueSatisfying(lastOffered -> assertThat(lastOffered.toInstant()).isEqualTo(NOW.toInstant()));
    }

    private void save(UUID userId, OfferStatus status, ZonedDateTime decided) {
        InterestOffer offer = chatOffer(userId, UUID.randomUUID(), status);
        offer.setDecided(decided);
        interestOfferRepository.save(offer);
    }

    private OfferStatus status(InterestOffer offer) {
        return interestOfferRepository.findById(offer.getId()).orElseThrow().getStatus();
    }

    private <T> T inTransaction(Supplier<T> work) {
        return new TransactionTemplate(transactionManager).execute(status -> work.get());
    }

    private static InterestOffer chatOffer(UUID userId, UUID chatId, OfferStatus status) {
        InterestOffer offer = base(userId, status);
        offer.setChannel(OfferChannel.CHAT);
        offer.setChatId(chatId);
        offer.setSourceMemoryIds(List.of());
        offer.setSourceMessageIds(List.of(UUID.randomUUID()));
        return offer;
    }

    private static InterestOffer discoveryOffer(UUID userId) {
        InterestOffer offer = base(userId, OfferStatus.PENDING);
        offer.setSourceMemoryIds(List.of(UUID.randomUUID()));
        return offer;
    }

    private static InterestOffer base(UUID userId, OfferStatus status) {
        InterestOffer offer = new InterestOffer();
        offer.setUserId(userId);
        offer.setAgentType(AgentType.NEWS);
        offer.setTopicKey("sports.formula-1");
        offer.setLabel("Formula 1");
        offer.setQuery("Formula 1 race results");
        offer.setRationale("You follow every race.");
        offer.setConfidence(0.9);
        offer.setStatus(status);
        offer.setCreated(NOW);
        offer.setExpires(NOW.plusDays(3));
        return offer;
    }
}
