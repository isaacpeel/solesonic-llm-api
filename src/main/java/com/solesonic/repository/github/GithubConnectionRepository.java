package com.solesonic.repository.github;

import com.solesonic.model.github.auth.GithubAccessToken;
import com.solesonic.model.github.auth.GithubConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.encrypt.BytesEncryptor;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

import java.util.Optional;
import java.util.UUID;

/**
 * {@code github_connection}. Plain SQL rather than an entity, because the token must be read again once the row is
 * locked: JPA would answer that second read with the copy the request already holds.
 */
@Repository
public class GithubConnectionRepository {

    private static final String SELECT = "select github_login, token from github_connection where user_id = :userId";

    private final JdbcClient jdbcClient;
    private final BytesEncryptor encryptor;
    private final JsonMapper jsonMapper;

    public GithubConnectionRepository(JdbcClient jdbcClient, BytesEncryptor encryptor, JsonMapper jsonMapper) {
        this.jdbcClient = jdbcClient;
        this.encryptor = encryptor;
        this.jsonMapper = jsonMapper;
    }

    public Optional<GithubConnection> find(UUID userId) {
        return query(SELECT, userId);
    }

    /**
     * {@link #find}, holding the row for the rest of the transaction.
     */
    public Optional<GithubConnection> lock(UUID userId) {
        return query(SELECT + " for update", userId);
    }

    private Optional<GithubConnection> query(String sql, UUID userId) {
        return jdbcClient.sql(sql)
                .param("userId", userId)
                .query((resultSet, _) -> new GithubConnection(userId, resultSet.getString("github_login"),
                        jsonMapper.readValue(encryptor.decrypt(resultSet.getBytes("token")), GithubAccessToken.class)))
                .optional();
    }

    /**
     * Replaces the user's connection if they have one.
     */
    public void save(GithubConnection githubConnection) {
        jdbcClient.sql("""
                        insert into github_connection (user_id, token, github_login, created, updated)
                        values (:userId, :token, :login, now(), now())
                        on conflict (user_id) do update
                           set token = excluded.token,
                               github_login = excluded.github_login,
                               updated = excluded.updated
                        """)
                .param("userId", githubConnection.userId())
                .param("token", encryptor.encrypt(jsonMapper.writeValueAsBytes(githubConnection.token())))
                .param("login", githubConnection.login())
                .update();
    }

    public void delete(UUID userId) {
        jdbcClient.sql("delete from github_connection where user_id = :userId")
                .param("userId", userId)
                .update();
    }
}
