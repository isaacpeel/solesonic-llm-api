package com.solesonic.service.github;

import com.solesonic.exception.github.GithubException;
import com.solesonic.exception.github.GithubException.Failure;
import com.solesonic.model.github.auth.GithubAccessToken;
import com.solesonic.model.github.auth.GithubConnection;
import com.solesonic.repository.github.GithubConnectionRepository;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class GithubTokenServiceTest {

    private static final UUID USER = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-01-01T12:00:00Z");

    private final GithubConnectionRepository repository = mock(GithubConnectionRepository.class);
    private final GithubOauthClient oauthClient = mock(GithubOauthClient.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final GithubTokenService githubTokenService =
            new GithubTokenService(repository, oauthClient, transactionManager, Clock.fixed(NOW, ZoneOffset.UTC));

    private static GithubConnection connection(String name, int secondsLeft) {
        return new GithubConnection(USER, "octocat", new GithubAccessToken("gho_" + name, "ghr_" + name, 28800,
                15897600, "repo", NOW.minusSeconds(28800 - secondsLeft), null));
    }

    @Test
    void aFreshTokenIsReturnedWithoutLockingAndWithTheTimeItHasLeft() {
        when(repository.find(USER)).thenReturn(Optional.of(connection("a", 900)));

        assertThat(githubTokenService.mintToken(USER)).satisfies(response -> {
            assertThat(response.accessToken()).isEqualTo("gho_a");
            assertThat(response.expiresInSeconds()).isEqualTo(900);
            assertThat(response.issuedAt().toInstant()).isEqualTo(NOW);
        });
        verify(repository, never()).lock(any());
        verifyNoInteractions(oauthClient, transactionManager);
    }

    @Test
    void aTokenAboutToExpireIsRefreshedUnderTheLockAndTheNewRefreshTokenSaved() {
        GithubConnection renewed = connection("b", 28800);
        when(repository.find(USER)).thenReturn(Optional.of(connection("a", 599)));
        when(repository.lock(USER)).thenReturn(Optional.of(connection("a", 599)));
        when(oauthClient.refresh("ghr_a")).thenReturn(renewed.token());

        assertThat(githubTokenService.accessToken(USER)).isEqualTo(renewed.token());

        InOrder order = inOrder(transactionManager, repository, oauthClient);
        order.verify(transactionManager).getTransaction(any());
        order.verify(repository).lock(USER);
        order.verify(oauthClient).refresh("ghr_a");
        order.verify(repository).save(renewed);
        order.verify(transactionManager).commit(any());
    }

    @Test
    void aRequestThatWaitedForTheLockUsesTheTokenTheOtherOneSaved() {
        when(repository.find(USER)).thenReturn(Optional.of(connection("a", 0)));
        when(repository.lock(USER)).thenReturn(Optional.of(connection("b", 28800)));

        assertThat(githubTokenService.accessToken(USER).accessToken()).isEqualTo("gho_b");
        verify(oauthClient, never()).refresh(any());
        verify(repository, never()).save(any());
    }

    @Test
    void aFailedRefreshSavesNothing() {
        when(repository.find(USER)).thenReturn(Optional.of(connection("a", 0)));
        when(repository.lock(USER)).thenReturn(Optional.of(connection("a", 0)));
        when(oauthClient.refresh("ghr_a")).thenThrow(new GithubException(Failure.UPSTREAM_UNAVAILABLE, "down"));

        assertThat(catchThrowableOfType(GithubException.class, () -> githubTokenService.accessToken(USER)).failure())
                .isEqualTo(Failure.UPSTREAM_UNAVAILABLE);
        verify(repository, never()).save(any());
    }

    @Test
    void aUserWithoutAConnectionMustConnect() {
        when(repository.find(USER)).thenReturn(Optional.empty());

        assertThat(catchThrowableOfType(GithubException.class, () -> githubTokenService.mintToken(USER)).failure())
                .isEqualTo(Failure.RECONNECT_REQUIRED);
    }
}
