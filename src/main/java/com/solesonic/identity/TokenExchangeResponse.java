package com.solesonic.identity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Keycloak's answer to a standard token exchange (RFC 8693), the fields this application reads.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TokenExchangeResponse(
        @JsonProperty("access_token") String accessToken,
        @JsonProperty("expires_in") Long expiresIn,
        @JsonProperty("issued_token_type") String issuedTokenType) {

    @Override
    public String toString() {
        return "TokenExchangeResponse[accessToken=<redacted>, expiresIn=" + expiresIn + ", issuedTokenType=" + issuedTokenType + "]";
    }
}
