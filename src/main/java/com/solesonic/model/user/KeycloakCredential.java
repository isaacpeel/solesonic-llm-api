package com.solesonic.model.user;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * The part of Keycloak's {@code CredentialRepresentation} we read. {@code credentialData} and
 * {@code secretData} are deliberately not mapped, so key material never enters this application.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record KeycloakCredential(String id, String type, String userLabel, Long createdDate) {
}
