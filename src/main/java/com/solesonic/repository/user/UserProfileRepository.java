package com.solesonic.repository.user;

import com.solesonic.model.user.UserDirectoryEntry;
import com.solesonic.model.user.UserProfile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class UserProfileRepository {

    /**
     * Keycloak names the user behind every client's service account {@code service-account-<clientId>}.
     * Those are machine identities that call the API with client credentials, not people to pick.
     */
    static final String SERVICE_ACCOUNT_PATTERN = "service-account-%";

    private final JdbcClient jdbcClient;

    public UserProfileRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * Rewrites the row only when something changed. A field the token did not carry keeps its stored
     * value rather than being cleared. A login proves the account exists, so it clears {@code removed}.
     */
    public void save(UserProfile userProfile) {
        jdbcClient.sql("""
                        insert into user_profile (user_id, username, email, display_name, updated)
                        values (:userId, :username, :email, :displayName, now())
                        on conflict (user_id) do update
                           set username = coalesce(excluded.username, user_profile.username),
                               email = coalesce(excluded.email, user_profile.email),
                               display_name = coalesce(excluded.display_name, user_profile.display_name),
                               updated = excluded.updated,
                               removed = null
                         where (user_profile.username, user_profile.email, user_profile.display_name)
                               is distinct from
                               (coalesce(excluded.username, user_profile.username),
                                coalesce(excluded.email, user_profile.email),
                                coalesce(excluded.display_name, user_profile.display_name))
                            or user_profile.removed is not null
                        """)
                .param("userId", userProfile.userId())
                .param("username", userProfile.username())
                .param("email", userProfile.email())
                .param("displayName", userProfile.displayName())
                .update();
    }

    public Optional<UserProfile> findById(UUID userId) {
        return jdbcClient.sql("select user_id, username, email, display_name from user_profile where user_id = :userId")
                .param("userId", userId)
                .query((resultSet, _) -> profile(resultSet))
                .optional();
    }

    public List<UserProfile> findAllById(Collection<UUID> userIds) {
        if (userIds.isEmpty()) {
            return List.of();
        }

        return jdbcClient.sql("select user_id, username, email, display_name from user_profile where user_id in (:userIds)")
                .param("userIds", userIds)
                .query((resultSet, _) -> profile(resultSet))
                .list();
    }

    /**
     * Case-insensitive. A username can outlive its account — deleted and created again under a new
     * id — so the most recently seen holder wins.
     */
    public Optional<UUID> findUserIdByUsername(String username) {
        return jdbcClient.sql("""
                        select user_id
                          from user_profile
                         where lower(username) = lower(:username)
                         order by updated desc
                         limit 1
                        """)
                .param("username", username)
                .query((resultSet, _) -> resultSet.getObject("user_id", UUID.class))
                .optional();
    }

    /**
     * {@link #findUserIdByUsername} narrowed to accounts not known to be removed and not Keycloak
     * service accounts: someone who can be invited to something.
     */
    public Optional<UUID> findActiveUserIdByUsername(String username) {
        return jdbcClient.sql("""
                        select user_id
                          from user_profile
                         where lower(username) = lower(:username)
                           and removed is null
                           and lower(username) not like :serviceAccountPattern
                         order by updated desc
                         limit 1
                        """)
                .param("username", username)
                .param("serviceAccountPattern", SERVICE_ACCOUNT_PATTERN)
                .query((resultSet, _) -> resultSet.getObject("user_id", UUID.class))
                .optional();
    }

    /**
     * Active accounts for the user directory, never the caller and never a Keycloak service account:
     * those whose username starts with the
     * query or whose display name contains it, case-insensitively, by username. An empty query matches
     * everyone. A username is returned once, for the holder seen most recently. {@code %}, {@code _}
     * and {@code \} in the query are literals, not wildcards. Never selects the email.
     */
    public List<UserDirectoryEntry> searchActive(String query, UUID excludeUserId, int limit) {
        String text = query == null ? "" : query;

        return jdbcClient.sql("""
                        select user_id, username, display_name
                          from (select distinct on (lower(username)) user_id, username, display_name
                                  from user_profile
                                 where removed is null
                                   and username is not null
                                   and lower(username) not like :serviceAccountPattern
                                   and user_id <> :excludeUserId
                                   and (:query = ''
                                        or lower(username) like lower(:pattern) || '%' escape '\\'
                                        or lower(display_name) like '%' || lower(:pattern) || '%' escape '\\')
                                 order by lower(username), updated desc) matches
                         order by lower(username)
                         limit :limit
                        """)
                .param("excludeUserId", excludeUserId)
                .param("serviceAccountPattern", SERVICE_ACCOUNT_PATTERN)
                .param("query", text)
                .param("pattern", escapeLike(text))
                .param("limit", limit)
                .query((resultSet, _) -> new UserDirectoryEntry(resultSet.getObject("user_id", UUID.class),
                        resultSet.getString("username"),
                        resultSet.getString("display_name")))
                .list();
    }

    /**
     * Makes {@code text} match itself literally inside a {@code like} pattern that uses {@code \} as
     * its escape character.
     */
    public static String escapeLike(String text) {
        return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static UserProfile profile(ResultSet resultSet) throws SQLException {
        return new UserProfile(resultSet.getObject("user_id", UUID.class),
                resultSet.getString("username"),
                resultSet.getString("email"),
                resultSet.getString("display_name"));
    }
}
