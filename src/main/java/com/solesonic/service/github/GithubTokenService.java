package com.solesonic.service.github;

import com.solesonic.exception.github.GithubException;
import com.solesonic.exception.github.GithubException.Failure;
import com.solesonic.model.github.auth.GithubAccessToken;
import com.solesonic.model.github.auth.GithubConnection;
import com.solesonic.model.github.broker.GithubTokenResponse;
import com.solesonic.repository.github.GithubConnectionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.UUID;

/**
 * Hands out a user's GitHub access token, and is the only place that refreshes one.
 * <p>
 * A GitHub refresh token works once. So a refresh holds the user's row: a second request at the same moment waits,
 * reads the row again and finds the new token instead of using the old refresh token a second time.
 */
@Service
public class GithubTokenService {
    private static final Logger log = LoggerFactory.getLogger(GithubTokenService.class);

    static final long MINIMUM_SECONDS_LEFT = Duration.ofMinutes(10).toSeconds();

    private final GithubConnectionRepository githubConnectionRepository;
    private final GithubOauthClient githubOauthClient;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public GithubTokenService(GithubConnectionRepository githubConnectionRepository,
                              GithubOauthClient githubOauthClient,
                              PlatformTransactionManager transactionManager,
                              Clock clock) {
        this.githubConnectionRepository = githubConnectionRepository;
        this.githubOauthClient = githubOauthClient;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    public GithubTokenResponse mintToken(UUID userId) {
        GithubAccessToken token = accessToken(userId);

        return new GithubTokenResponse(token.accessToken(), token.secondsLeft(clock.instant()),
                ZonedDateTime.now(clock), userId);
    }

    /**
     * The user's token, refreshed first when it has less than 10 minutes left. The refresh is committed when this
     * returns, so a failure of whatever the caller does next can't lose the new refresh token.
     */
    public GithubAccessToken accessToken(UUID userId) {
        GithubAccessToken token = githubConnectionRepository.find(userId)
                .orElseThrow(() -> notConnected(userId))
                .token();

        if (fresh(token)) {
            return token;
        }

        return transactionTemplate.execute(_ -> refresh(userId));
    }

    private GithubAccessToken refresh(UUID userId) {
        GithubConnection locked = githubConnectionRepository.lock(userId).orElseThrow(() -> notConnected(userId));

        if (fresh(locked.token())) {
            return locked.token();
        }

        log.info("Refreshing the GitHub token of user {}", userId);

        GithubAccessToken refreshed = githubOauthClient.refresh(locked.token().refreshToken());
        githubConnectionRepository.save(new GithubConnection(userId, locked.login(), refreshed));

        return refreshed;
    }

    private boolean fresh(GithubAccessToken token) {
        return token.secondsLeft(clock.instant()) >= MINIMUM_SECONDS_LEFT;
    }

    private static GithubException notConnected(UUID userId) {
        return new GithubException(Failure.RECONNECT_REQUIRED, "No GitHub connection for user " + userId);
    }
}
