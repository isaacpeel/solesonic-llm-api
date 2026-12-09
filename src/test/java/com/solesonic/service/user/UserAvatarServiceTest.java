package com.solesonic.service.user;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;

import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserAvatarServiceTest {
    private static final String PNG = "data:image/png;base64,"
            + Base64.getEncoder().encodeToString(new byte[]{
            (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4});
    private static final String JPEG = "data:image/jpeg;base64,"
            + Base64.getEncoder().encodeToString(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2});
    private static final String WEBP = "data:image/webp;base64,"
            + Base64.getEncoder().encodeToString("RIFF\0\0\0\0WEBPVP8 ".getBytes());

    @Mock
    private KeycloakUserClient keycloakUserClient;

    @Test
    void acceptsEachWhitelistedRasterTypeAndStoresIt() {
        UserAvatarService service = new UserAvatarService(keycloakUserClient);

        service.setAvatar(UUID.randomUUID(), PNG);
        service.setAvatar(UUID.randomUUID(), JPEG);
        service.setAvatar(UUID.randomUUID(), WEBP);

        verify(keycloakUserClient).updatePicture(any(), ArgumentMatchers.contains("data:image/png;base64,"));
        verify(keycloakUserClient).updatePicture(any(), ArgumentMatchers.contains("data:image/jpeg;base64,"));
        verify(keycloakUserClient).updatePicture(any(), ArgumentMatchers.contains("data:image/webp;base64,"));
    }

    @Test
    void rejectsSvg() {
        UserAvatarService service = new UserAvatarService(keycloakUserClient);

        assertThatThrownBy(() -> service.setAvatar(UUID.randomUUID(), "data:image/svg+xml;base64,PHN2Zz48L3N2Zz4="))
                .isInstanceOfSatisfying(AvatarRejectedException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE));

        verify(keycloakUserClient, never()).updatePicture(any(), any());
    }

    @Test
    void rejectsMagicBytesThatDoNotMatchTheDeclaredType() {
        UserAvatarService service = new UserAvatarService(keycloakUserClient);

        // A PNG header declared as webp.
        assertThatThrownBy(() -> service.setAvatar(UUID.randomUUID(),
                "data:image/webp;base64," + Base64.getEncoder().encodeToString(new byte[]{
                        (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4})))
                .isInstanceOfSatisfying(AvatarRejectedException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE));
    }

    @Test
    void rejectsAnOversizedImage() {
        UserAvatarService service = new UserAvatarService(keycloakUserClient);
        byte[] oversized = new byte[UserAvatarService.MAX_DECODED_BYTES + 1];
        // Give it a valid JPEG header so the size check is the one that fires.
        oversized[0] = (byte) 0xFF;
        oversized[1] = (byte) 0xD8;
        oversized[2] = (byte) 0xFF;

        assertThatThrownBy(() -> service.setAvatar(UUID.randomUUID(),
                "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(oversized)))
                .isInstanceOfSatisfying(AvatarRejectedException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE));
    }

    @Test
    void rejectsMalformedInput() {
        UserAvatarService service = new UserAvatarService(keycloakUserClient);

        assertThatThrownBy(() -> service.setAvatar(UUID.randomUUID(), null))
                .isInstanceOfSatisfying(AvatarRejectedException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.setAvatar(UUID.randomUUID(), "https://example.com/avatar.png"))
                .isInstanceOfSatisfying(AvatarRejectedException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.setAvatar(UUID.randomUUID(), "data:image/png;base64,!!!not-base64!!!"))
                .isInstanceOfSatisfying(AvatarRejectedException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void removeClearsTheAttribute() {
        UserAvatarService service = new UserAvatarService(keycloakUserClient);
        UUID userId = UUID.randomUUID();

        service.removeAvatar(userId);

        verify(keycloakUserClient).updatePicture(userId, null);
    }

    @Test
    void picturesReturnsWhatKeycloakHasAndCachesIt() {
        UUID withPicture = UUID.randomUUID();
        UUID without = UUID.randomUUID();
        when(keycloakUserClient.findPicture(withPicture)).thenReturn(Optional.of(WEBP));
        when(keycloakUserClient.findPicture(without)).thenReturn(Optional.empty());
        UserAvatarService service = new UserAvatarService(keycloakUserClient);

        assertThat(service.pictures(List.of(withPicture, without))).containsExactly(Map.entry(withPicture, WEBP));

        // The second call is served from the brief cache, not Keycloak again.
        assertThat(service.pictures(List.of(withPicture, without))).containsExactly(Map.entry(withPicture, WEBP));
        verify(keycloakUserClient, Mockito.times(2)).findPicture(any());
    }

    @Test
    void aKeycloakOutageDegradesToNoAvatar() {
        when(keycloakUserClient.findPicture(any())).thenThrow(new IllegalStateException("Keycloak is down"));
        UserAvatarService service = new UserAvatarService(keycloakUserClient);

        assertThat(service.pictures(List.of(UUID.randomUUID()))).isEmpty();
    }

    @Test
    void reportsAKeycloakRefusalAsBadGateway() {
        UserAvatarService service = new UserAvatarService(keycloakUserClient);
        Mockito.doThrow(HttpClientErrorException.create(HttpStatus.FORBIDDEN, "Forbidden", null, null, null))
                .when(keycloakUserClient).updatePicture(any(), any());

        assertThatThrownBy(() -> service.setAvatar(UUID.randomUUID(), PNG))
                .isInstanceOfSatisfying(AvatarRejectedException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY));
        assertThatThrownBy(() -> service.removeAvatar(UUID.randomUUID()))
                .isInstanceOfSatisfying(AvatarRejectedException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY));
    }
}
