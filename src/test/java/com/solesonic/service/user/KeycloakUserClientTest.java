package com.solesonic.service.user;

import com.solesonic.model.user.KeycloakAccount;
import com.solesonic.model.user.Passkey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class KeycloakUserClientTest {
    private static final String ADMIN_URI = "https://auth.example.com/admin/realms/izzy-bot";
    private static final UUID USER_ID = UUID.randomUUID();

    private MockRestServiceServer server;
    private KeycloakUserClient keycloakUserClient;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(ADMIN_URI);
        server = MockRestServiceServer.bindTo(builder).build();
        keycloakUserClient = new KeycloakUserClient(builder.build());
    }

    @Test
    void readsTheAccountIgnoringFieldsItDoesNotUse() {
        server.expect(requestTo(ADMIN_URI + "/users/" + USER_ID))
                .andRespond(withSuccess("""
                        {"id":"%s","username":"sam","email":"sam@example.com","enabled":true,"emailVerified":true,"createdTimestamp":1}
                        """.formatted(USER_ID), MediaType.APPLICATION_JSON));

        assertThat(keycloakUserClient.find(USER_ID)).contains(new KeycloakAccount("sam", "sam@example.com", true));
    }

    @Test
    void aMissingUserIsEmpty() {
        server.expect(requestTo(ADMIN_URI + "/users/" + USER_ID))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThat(keycloakUserClient.find(USER_ID)).isEmpty();
    }

    /**
     * Only a 404 means gone. A refusal or an outage must throw, never read as a deletion.
     */
    @Test
    void anyOtherFailureThrows() {
        server.expect(requestTo(ADMIN_URI + "/users/" + USER_ID))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));

        assertThatThrownBy(() -> keycloakUserClient.find(USER_ID)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anUnreadableRealmFailsVerification() {
        server.expect(requestTo(ADMIN_URI + "/users/count"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> keycloakUserClient.verifyRealm()).isInstanceOf(RuntimeException.class);
    }

    @Test
    void aReadableRealmVerifies() {
        server.expect(requestTo(ADMIN_URI + "/users/count"))
                .andRespond(withSuccess("10", MediaType.APPLICATION_JSON));

        keycloakUserClient.verifyRealm();

        server.verify();
    }

    @Test
    void updatePictureSetsTheAttributeAndPreservesTheOthers() {
        server.expect(requestTo(ADMIN_URI + "/users/" + USER_ID))
                .andRespond(withSuccess("""
                        {"id":"%s","username":"sam","attributes":{"location":["Austin"]}}
                        """.formatted(USER_ID), MediaType.APPLICATION_JSON));
        server.expect(requestTo(ADMIN_URI + "/users/" + USER_ID))
                .andExpect(content().json("""
                        {"username":"sam","attributes":{"location":["Austin"],"picture":["data:image/webp;base64,AAA="]}}
                        """))
                .andRespond(withNoContent());

        keycloakUserClient.updatePicture(USER_ID, "data:image/webp;base64,AAA=");

        server.verify();
    }

    @Test
    void updatePictureWithNullClearsTheAttribute() {
        server.expect(requestTo(ADMIN_URI + "/users/" + USER_ID))
                .andRespond(withSuccess("""
                        {"id":"%s","username":"sam","attributes":{"picture":["data:image/webp;base64,AAA="],"location":["Austin"]}}
                        """.formatted(USER_ID), MediaType.APPLICATION_JSON));
        server.expect(requestTo(ADMIN_URI + "/users/" + USER_ID))
                .andExpect(jsonPath("$.attributes.location").isArray())
                .andExpect(jsonPath("$.attributes.picture").doesNotExist())
                .andRespond(withNoContent());

        keycloakUserClient.updatePicture(USER_ID, null);

        server.verify();
    }

    /**
     * Unlike {@link #find}, a 404 on a write is a failure: a vanished account must not read as a
     * successful upload.
     */
    @Test
    void updatePictureFailsOnAMissingUser() {
        server.expect(requestTo(ADMIN_URI + "/users/" + USER_ID))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> keycloakUserClient.updatePicture(USER_ID, "data:image/webp;base64,AAA="))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void findPictureReturnsTheFirstStoredValue() {
        server.expect(requestTo(ADMIN_URI + "/users/" + USER_ID))
                .andRespond(withSuccess("""
                        {"id":"%s","username":"sam","attributes":{"picture":["data:image/webp;base64,AAA="]}}
                        """.formatted(USER_ID), MediaType.APPLICATION_JSON));

        assertThat(keycloakUserClient.findPicture(USER_ID)).contains("data:image/webp;base64,AAA=");
    }

    @Test
    void findPictureIsEmptyWhenTheUserHasNoneOrIsGone() {
        server.expect(requestTo(ADMIN_URI + "/users/" + USER_ID))
                .andRespond(withSuccess("""
                        {"id":"%s","username":"sam"}
                        """.formatted(USER_ID), MediaType.APPLICATION_JSON));
        server.expect(requestTo(ADMIN_URI + "/users/" + USER_ID))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThat(keycloakUserClient.findPicture(USER_ID)).isEmpty();
        assertThat(keycloakUserClient.findPicture(USER_ID)).isEmpty();
    }

    @Test
    void findPasskeysKeepsOnlyPasswordlessCredentials() {
        server.expect(requestTo(ADMIN_URI + "/users/" + USER_ID + "/credentials"))
                .andRespond(withSuccess("""
                        [
                          {"id":"password-1","type":"password","createdDate":1,"credentialData":"{}"},
                          {"id":"second-factor-1","type":"webauthn","userLabel":"Key","createdDate":2,"credentialData":"{}"},
                          {"id":"passkey-1","type":"webauthn-passwordless","userLabel":"Phone","createdDate":1766361600000,"credentialData":"{}"}
                        ]
                        """, MediaType.APPLICATION_JSON));

        assertThat(keycloakUserClient.findPasskeys(USER_ID))
                .containsExactly(new Passkey("passkey-1", "Phone", Instant.ofEpochMilli(1766361600000L)));
    }

    @Test
    void findPasskeysIsEmptyForAMissingUser() {
        server.expect(requestTo(ADMIN_URI + "/users/" + USER_ID + "/credentials"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThat(keycloakUserClient.findPasskeys(USER_ID)).isEmpty();
    }

    @Test
    void findPasskeysThrowsOnAnyOtherFailure() {
        server.expect(requestTo(ADMIN_URI + "/users/" + USER_ID + "/credentials"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> keycloakUserClient.findPasskeys(USER_ID)).isInstanceOf(IllegalStateException.class);
    }
}
