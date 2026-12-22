package com.solesonic.service.user;

import com.solesonic.model.user.KeycloakAccount;
import com.solesonic.model.user.KeycloakCredential;
import com.solesonic.model.user.Passkey;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.solesonic.config.keycloak.KeycloakAdminConfig.KEYCLOAK_ADMIN_REST_CLIENT;

/**
 * Looks users up in Keycloak. Only a {@code 404} for the user means the account is gone; every
 * other failure throws, so an outage can never be mistaken for a deletion.
 */
@Service
public class KeycloakUserClient {
    /**
     * Keycloak's native picture attribute, per https://www.keycloak.org/ui-customization/avatars.
     * Our value is a base64 data URI the service account writes on the user's behalf — never a
     * user-supplied URL.
     */
    static final String PICTURE_ATTRIBUTE = "picture";

    private static final ParameterizedTypeReference<Map<String, Object>> USER_REPRESENTATION =
            new ParameterizedTypeReference<>() {
            };

    private static final String PASSKEY_CREDENTIAL_TYPE = "webauthn-passwordless";

    private static final ParameterizedTypeReference<List<KeycloakCredential>> CREDENTIALS =
            new ParameterizedTypeReference<>() {
            };

    private final RestClient keycloakAdminRestClient;

    public KeycloakUserClient(@Qualifier(KEYCLOAK_ADMIN_REST_CLIENT) RestClient keycloakAdminRestClient) {
        this.keycloakAdminRestClient = keycloakAdminRestClient;
    }

    /**
     * Proves the admin URI names a realm this client can read. A wrong realm answers {@code 404} to
     * every user lookup, which would otherwise read as every user having been removed.
     */
    public void verifyRealm() {
        keycloakAdminRestClient.get()
                .uri("/users/count")
                .retrieve()
                .toBodilessEntity();
    }

    /**
     * @return the account, or empty when Keycloak has no user with this id
     */
    public Optional<KeycloakAccount> find(UUID userId) {
        return keycloakAdminRestClient.get()
                .uri("/users/{userId}", userId)
                .exchange((_, response) -> {
                    if (response.getStatusCode().isSameCodeAs(HttpStatus.NOT_FOUND)) {
                        return Optional.empty();
                    }

                    if (!response.getStatusCode().is2xxSuccessful()) {
                        throw new IllegalStateException("Keycloak answered " + response.getStatusCode().value() + " for a user lookup");
                    }

                    return Optional.ofNullable(response.bodyTo(KeycloakAccount.class));
                });
    }

    /**
     * Sets or clears the native {@code picture} attribute on the user's behalf. The full user
     * representation is fetched and merged, so every other attribute survives the write. Unlike
     * {@link #find}, a 404 here is a failure: this writes, and a vanished account must not read
     * as a successful upload.
     *
     * @param dataUriOrNull the validated data URI to store, or null to remove the attribute
     */
    public void updatePicture(UUID userId, String dataUriOrNull) {
        Map<String, Object> user = fetchUserRepresentation(userId);

        @SuppressWarnings("unchecked")
        Map<String, Object> attributes = (Map<String, Object>) user.computeIfAbsent("attributes",
                _ -> new LinkedHashMap<String, Object>());

        if (dataUriOrNull == null) {
            attributes.remove(PICTURE_ATTRIBUTE);
        } else {
            attributes.put(PICTURE_ATTRIBUTE, List.of(dataUriOrNull));
        }

        keycloakAdminRestClient.put()
                .uri("/users/{userId}", userId)
                .body(user)
                .retrieve()
                .toBodilessEntity();
    }

    /**
     * @return the stored {@code picture} attribute's first value, or empty when the user is gone
     * or has no picture
     */
    public Optional<String> findPicture(UUID userId) {
        return keycloakAdminRestClient.get()
                .uri("/users/{userId}", userId)
                .exchange((_, response) -> {
                    if (response.getStatusCode().isSameCodeAs(HttpStatus.NOT_FOUND)) {
                        return Optional.empty();
                    }

                    if (!response.getStatusCode().is2xxSuccessful()) {
                        throw new IllegalStateException("Keycloak answered " + response.getStatusCode().value() + " for a user lookup");
                    }

                    Map<String, Object> user = response.bodyTo(USER_REPRESENTATION);

                    if (user == null || !(user.get("attributes") instanceof Map<?, ?> attributes)) {
                        return Optional.empty();
                    }

                    if (attributes.get(PICTURE_ATTRIBUTE) instanceof List<?> pictures
                            && !pictures.isEmpty()
                            && pictures.getFirst() instanceof String picture
                            && !picture.isBlank()) {
                        return Optional.of(picture);
                    }

                    return Optional.empty();
                });
    }

    /**
     * @return the user's passkeys, or an empty list when they have none or Keycloak has no such user
     */
    public List<Passkey> findPasskeys(UUID userId) {
        return keycloakAdminRestClient.get()
                .uri("/users/{userId}/credentials", userId)
                .exchange((_, response) -> {
                    if (response.getStatusCode().isSameCodeAs(HttpStatus.NOT_FOUND)) {
                        return List.of();
                    }

                    if (!response.getStatusCode().is2xxSuccessful()) {
                        throw new IllegalStateException("Keycloak answered " + response.getStatusCode().value() + " for a credential lookup");
                    }

                    List<KeycloakCredential> credentials = response.bodyTo(CREDENTIALS);

                    if (credentials == null) {
                        return List.of();
                    }

                    return credentials.stream()
                            .filter(credential -> PASSKEY_CREDENTIAL_TYPE.equals(credential.type()))
                            .map(KeycloakUserClient::toPasskey)
                            .toList();
                });
    }

    private static Passkey toPasskey(KeycloakCredential credential) {
        Instant createdAt = credential.createdDate() == null ? null : Instant.ofEpochMilli(credential.createdDate());

        return new Passkey(credential.id(), credential.userLabel(), createdAt);
    }

    private Map<String, Object> fetchUserRepresentation(UUID userId) {
        return keycloakAdminRestClient.get()
                .uri("/users/{userId}", userId)
                .exchange((_, response) -> {
                    if (!response.getStatusCode().is2xxSuccessful()) {
                        throw new IllegalStateException("Keycloak answered " + response.getStatusCode().value() + " for a user update");
                    }

                    return response.bodyTo(USER_REPRESENTATION);
                });
    }
}
