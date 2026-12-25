package com.solesonic.api.user;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.solesonic.model.atlassian.auth.AtlassianAccessToken;
import com.solesonic.model.google.auth.GoogleAccessToken;
import com.solesonic.model.user.UserPreferences;
import com.solesonic.service.security.ResourceOwnershipService;
import com.solesonic.model.user.AvatarFraming;
import com.solesonic.model.user.Passkey;
import com.solesonic.service.user.AvatarFramingService;
import com.solesonic.service.user.AvatarRejectedException;
import com.solesonic.service.user.KeycloakUserClient;
import com.solesonic.service.user.UserAvatarService;
import com.solesonic.service.user.UserPreferencesService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
public class UserControllerTest {

    private MockMvc mockMvc;

    private final JsonMapper jsonMapper = JsonMapper.builder()
            .changeDefaultPropertyInclusion(incl ->
                    incl.withValueInclusion(JsonInclude.Include.NON_NULL))
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    @Mock
    private UserPreferencesService userPreferencesService;

    @Mock
    private ResourceOwnershipService resourceOwnershipService;

    @Mock
    private UserAvatarService userAvatarService;

    @Mock
    private AvatarFramingService avatarFramingService;

    @Mock
    private KeycloakUserClient keycloakUserClient;

    @InjectMocks
    private UserController userController;

    private UUID userId;
    private UserPreferences userPreferences;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();

        // Set up UserPreferences
        userPreferences = new UserPreferences();
        userPreferences.setUserId(userId);
        userPreferences.setChatSimilarityThreshold(0.5);
        userPreferences.setUserSimilarityThreshold(0.7);
        userPreferences.setGlobalSimilarityThreshold(0.7);
        userPreferences.setCreated(ZonedDateTime.now());
        userPreferences.setUpdated(ZonedDateTime.now());

        // The matching-subject path succeeds unless a test below stubs otherwise.
        lenient().when(resourceOwnershipService.isOwner(eq(userId), any())).thenReturn(true);

        // Set up MockMvc
        mockMvc = MockMvcBuilders.standaloneSetup(userController).build();
    }

    @Test
    void testGetUserPreferences() throws Exception {
        
        when(userPreferencesService.get(userId)).thenReturn(userPreferences);

         
        mockMvc.perform(get("/users/{userId}/preferences", userId))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.userId").value(userId.toString()))
                .andExpect(jsonPath("$.chatSimilarityThreshold").value(0.5))
                .andExpect(jsonPath("$.userSimilarityThreshold").value(0.7))
                .andExpect(jsonPath("$.globalSimilarityThreshold").value(0.7));
    }

    @Test
    void testSaveUserPreferences() throws Exception {
        
        when(userPreferencesService.save(eq(userId), any(UserPreferences.class))).thenReturn(userPreferences);

         
        mockMvc.perform(post("/users/{userId}/preferences", userId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(userPreferences)))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.chatSimilarityThreshold").value(0.5))
                .andExpect(jsonPath("$.userSimilarityThreshold").value(0.7))
                .andExpect(jsonPath("$.globalSimilarityThreshold").value(0.7));
    }

    @Test
    void testUpdateUserPreferences() throws Exception {
        
        when(userPreferencesService.update(eq(userId), any(UserPreferences.class))).thenReturn(userPreferences);

         
        mockMvc.perform(put("/users/{userId}/preferences", userId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(userPreferences)))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.userId").value(userId.toString()))
                .andExpect(jsonPath("$.chatSimilarityThreshold").value(0.5))
                .andExpect(jsonPath("$.userSimilarityThreshold").value(0.7))
                .andExpect(jsonPath("$.globalSimilarityThreshold").value(0.7));
    }

    /**
     * The response body must never carry either integration's tokens. This endpoint serializes the
     * JPA entity directly, so a field added without {@code @JsonIgnore} silently publishes an
     * access <em>and refresh</em> token to the browser. The connection state the client actually
     * needs travels as a boolean instead.
     */
    @Test
    void neverSerializesStoredTokens() throws Exception {
        userPreferences.setAtlassianAccessToken(AtlassianAccessToken.builder()
                .accessToken("atlassian-access-token")
                .refreshToken("atlassian-refresh-token")
                .build());

        userPreferences.setGoogleAccessToken(GoogleAccessToken.builder()
                .accessToken("google-access-token")
                .refreshToken("google-refresh-token")
                .build());

        userPreferences.setAtlassianAuthentication(true);
        userPreferences.setGoogleAuthentication(true);

        when(userPreferencesService.get(userId)).thenReturn(userPreferences);

        String responseBody = mockMvc.perform(get("/users/{userId}/preferences", userId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.atlassianAccessToken").doesNotExist())
                .andExpect(jsonPath("$.googleAccessToken").doesNotExist())
                .andExpect(jsonPath("$.atlassianAuthentication").value(true))
                .andExpect(jsonPath("$.googleAuthentication").value(true))
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThat(responseBody)
                .doesNotContain("atlassian-access-token")
                .doesNotContain("atlassian-refresh-token")
                .doesNotContain("google-access-token")
                .doesNotContain("google-refresh-token");
    }

    @Test
    void deniesGettingAnotherUsersPreferences() throws Exception {
        when(resourceOwnershipService.isOwner(eq(userId), any())).thenReturn(false);

        mockMvc.perform(get("/users/{userId}/preferences", userId))
                .andExpect(status().isForbidden());

        verify(userPreferencesService, never()).get(any());
    }

    @Test
    void deniesSavingAnotherUsersPreferences() throws Exception {
        when(resourceOwnershipService.isOwner(eq(userId), any())).thenReturn(false);

        mockMvc.perform(post("/users/{userId}/preferences", userId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(userPreferences)))
                .andExpect(status().isForbidden());

        verify(userPreferencesService, never()).save(any(), any(UserPreferences.class));
    }

    @Test
    void deniesUpdatingAnotherUsersPreferences() throws Exception {
        when(resourceOwnershipService.isOwner(eq(userId), any())).thenReturn(false);

        mockMvc.perform(put("/users/{userId}/preferences", userId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(userPreferences)))
                .andExpect(status().isForbidden());

        verify(userPreferencesService, never()).update(any(), any(UserPreferences.class));
    }

    @Test
    void testLinkAddress() throws Exception {
        UUID addressId = UUID.randomUUID();
        userPreferences.setAddressId(addressId);

        when(userPreferencesService.linkAddress(userId, addressId)).thenReturn(userPreferences);

        mockMvc.perform(put("/users/{userId}/preferences/{addressId}", userId, addressId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.addressId").value(addressId.toString()));
    }

    @Test
    void deniesLinkingAddressToAnotherUsersPreferences() throws Exception {
        UUID addressId = UUID.randomUUID();
        when(resourceOwnershipService.isOwner(eq(userId), any())).thenReturn(false);

        mockMvc.perform(put("/users/{userId}/preferences/{addressId}", userId, addressId))
                .andExpect(status().isForbidden());

        verify(userPreferencesService, never()).linkAddress(any(), any());
    }

    @Test
    void testPatchTimeZone() throws Exception {
        userPreferences.setTimeZone("America/Chicago");
        when(userPreferencesService.patch(eq(userId), any())).thenReturn(userPreferences);

        mockMvc.perform(patch("/users/{userId}/preferences", userId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"timeZone\":\"America/Chicago\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.timeZone").value("America/Chicago"))
                .andExpect(jsonPath("$.chatSimilarityThreshold").value(0.5));

        verify(userPreferencesService).patch(userId, new com.solesonic.model.user.UserPreferencesPatch("America/Chicago", null, null, null));
    }

    @Test
    void deniesPatchingAnotherUsersPreferences() throws Exception {
        when(resourceOwnershipService.isOwner(eq(userId), any())).thenReturn(false);

        mockMvc.perform(patch("/users/{userId}/preferences", userId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"timeZone\":\"America/Chicago\"}"))
                .andExpect(status().isForbidden());

        verify(userPreferencesService, never()).patch(any(), any());
    }

    @Test
    void testSetAvatar() throws Exception {
        mockMvc.perform(put("/users/{userId}/avatar", userId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"avatar\":\"data:image/webp;base64,UklGRiQAAABXRUJQVlA4IBgAAAAwAQCdASoBAAEAAQAceA==\"}"))
                .andExpect(status().isNoContent());

        verify(userAvatarService).setAvatar(eq(userId), any());
    }

    @Test
    void deniesSettingAnotherUsersAvatar() throws Exception {
        when(resourceOwnershipService.isOwner(eq(userId), any())).thenReturn(false);

        mockMvc.perform(put("/users/{userId}/avatar", userId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"avatar\":\"data:image/webp;base64,UklGRiQAAABXRUJQVlA4IBgAAAAwAQCdASoBAAEAAQAceA==\"}"))
                .andExpect(status().isForbidden());

        verify(userAvatarService, never()).setAvatar(any(), any());
    }

    @Test
    void rejectsAnInvalidAvatarWithTheValidationStatus() throws Exception {
        org.mockito.Mockito.doThrow(new AvatarRejectedException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "svg"))
                .when(userAvatarService).setAvatar(eq(userId), any());

        mockMvc.perform(put("/users/{userId}/avatar", userId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"avatar\":\"data:image/svg+xml;base64,PHN2Zz48L3N2Zz4=\"}"))
                .andExpect(status().isUnsupportedMediaType());
    }

    @Test
    void framesTheAvatarPhoto() throws Exception {
        when(avatarFramingService.frame(userId, "data:image/jpeg;base64,AAAA")).thenReturn(new AvatarFraming(0.25, 0.1, 0.5, 0.6));

        mockMvc.perform(post("/users/{userId}/avatar/framing", userId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"image\":\"data:image/jpeg;base64,AAAA\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.x").value(0.25))
                .andExpect(jsonPath("$.height").value(0.6));
    }

    @Test
    void reportsWhyAPhotoCouldNotBeFramed() throws Exception {
        when(avatarFramingService.frame(any(), any())).thenThrow(new AvatarRejectedException(HttpStatus.UNPROCESSABLE_ENTITY,
                "No face was found in that photo."));

        mockMvc.perform(post("/users/{userId}/avatar/framing", userId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"image\":\"data:image/jpeg;base64,AAAA\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.message").value("No face was found in that photo."));
    }

    @Test
    void deniesFramingForAnotherUser() throws Exception {
        when(resourceOwnershipService.isOwner(eq(userId), any())).thenReturn(false);

        mockMvc.perform(post("/users/{userId}/avatar/framing", userId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"image\":\"data:image/jpeg;base64,AAAA\"}"))
                .andExpect(status().isForbidden());

        verify(avatarFramingService, never()).frame(any(), any());
    }

    @Test
    void testRemoveAvatar() throws Exception {
        mockMvc.perform(delete("/users/{userId}/avatar", userId))
                .andExpect(status().isNoContent());

        verify(userAvatarService).removeAvatar(userId);
    }

    @Test
    void reportsAFailedRemovalWithItsStatus() throws Exception {
        org.mockito.Mockito.doThrow(new AvatarRejectedException(HttpStatus.BAD_GATEWAY, "keycloak"))
                .when(userAvatarService).removeAvatar(userId);

        mockMvc.perform(delete("/users/{userId}/avatar", userId))
                .andExpect(status().isBadGateway());
    }

    @Test
    void deniesRemovingAnotherUsersAvatar() throws Exception {
        when(resourceOwnershipService.isOwner(eq(userId), any())).thenReturn(false);

        mockMvc.perform(delete("/users/{userId}/avatar", userId))
                .andExpect(status().isForbidden());

        verify(userAvatarService, never()).removeAvatar(any());
    }

    @Test
    void listsTheCallersPasskeysWithoutKeyMaterial() throws Exception {
        when(keycloakUserClient.findPasskeys(userId))
                .thenReturn(List.of(new Passkey("passkey-1", "Phone", Instant.parse("2026-12-22T00:00:00Z"))));

        mockMvc.perform(get("/users/{userId}/passkeys", userId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].length()").value(3))
                .andExpect(jsonPath("$[0].id").value("passkey-1"))
                .andExpect(jsonPath("$[0].label").value("Phone"))
                .andExpect(jsonPath("$[0].createdAt").value("2026-12-22T00:00:00Z"));
    }

    @Test
    void deniesListingAnotherUsersPasskeys() throws Exception {
        when(resourceOwnershipService.isOwner(eq(userId), any())).thenReturn(false);

        mockMvc.perform(get("/users/{userId}/passkeys", userId))
                .andExpect(status().isForbidden());

        verify(keycloakUserClient, never()).findPasskeys(any());
    }
}
