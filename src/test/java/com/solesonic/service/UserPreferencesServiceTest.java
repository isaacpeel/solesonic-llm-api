package com.solesonic.service;

import com.solesonic.model.atlassian.auth.AtlassianAccessToken;
import com.solesonic.model.user.UserPreferences;
import com.solesonic.repository.AddressRepository;
import com.solesonic.repository.UserPreferencesRepository;
import com.solesonic.service.user.UserPreferencesService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
public class UserPreferencesServiceTest {

    @Mock
    private UserPreferencesRepository userPreferencesRepository;

    @Mock
    private AddressRepository addressRepository;

    @InjectMocks
    private UserPreferencesService userPreferencesService;

    private UUID userId;
    private UserPreferences userPreferences;
    private final Double defaultChatSimilarityThreshold = 0.5;
    private final Double defaultUserSimilarityThreshold = 0.7;
    private final Double defaultGlobalSimilarityThreshold = 0.7;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();

        // Set up UserPreferences
        userPreferences = new UserPreferences();
        userPreferences.setUserId(userId);
        userPreferences.setChatSimilarityThreshold(defaultChatSimilarityThreshold);
        userPreferences.setUserSimilarityThreshold(defaultUserSimilarityThreshold);
        userPreferences.setGlobalSimilarityThreshold(defaultGlobalSimilarityThreshold);
        userPreferences.setCreated(ZonedDateTime.now());
        userPreferences.setUpdated(ZonedDateTime.now());

        userPreferences.setAtlassianAccessToken(new AtlassianAccessToken(
                UUID.randomUUID(),
                "accessToken",
                "refreshToken",
                "tokenType",
                "scope",
                1,
                false,
                null,
                null,
                null,
                "error"
        ));

        // Set default values using ReflectionTestUtils
        ReflectionTestUtils.setField(userPreferencesService, "chatSimilarityThreshold", defaultChatSimilarityThreshold);
        ReflectionTestUtils.setField(userPreferencesService, "userSimilarityThreshold", defaultUserSimilarityThreshold);
        ReflectionTestUtils.setField(userPreferencesService, "globalSimilarityThreshold", defaultGlobalSimilarityThreshold);
    }

    @Test
    void testGetExistingUserPreferences() {
        when(userPreferencesRepository.findByUserId(userId)).thenReturn(Optional.of(userPreferences));
        UserPreferences result = userPreferencesService.get(userId);

        assertThat(result).isNotNull();
        assertThat(result.getUserId()).isEqualTo(userId);
        assertThat(result.getChatSimilarityThreshold()).isEqualTo(defaultChatSimilarityThreshold);
        assertThat(result.getUserSimilarityThreshold()).isEqualTo(defaultUserSimilarityThreshold);
        assertThat(result.getGlobalSimilarityThreshold()).isEqualTo(defaultGlobalSimilarityThreshold);
        assertThat(result.isAtlassianAuthentication()).isTrue();
        verify(userPreferencesRepository).findByUserId(userId);
    }

    @Test
    void testGetNonExistingUserPreferences() {
        
        when(userPreferencesRepository.findByUserId(userId)).thenReturn(Optional.empty());

        userPreferences.setAtlassianAccessToken(null);
        when(userPreferencesRepository.saveAndFlush(any(UserPreferences.class))).thenReturn(userPreferences);

        UserPreferences result = userPreferencesService.get(userId);

        
        assertThat(result).isNotNull();
        assertThat(result.getUserId()).isEqualTo(userId);
        assertThat(result.getChatSimilarityThreshold()).isEqualTo(defaultChatSimilarityThreshold);
        assertThat(result.getUserSimilarityThreshold()).isEqualTo(defaultUserSimilarityThreshold);
        assertThat(result.getGlobalSimilarityThreshold()).isEqualTo(defaultGlobalSimilarityThreshold);
        assertThat(result.isAtlassianAuthentication()).isFalse();
        verify(userPreferencesRepository).findByUserId(userId);
        verify(userPreferencesRepository).saveAndFlush(any(UserPreferences.class));
    }

    @Test
    void testFindAll() {
        
        UserPreferences anotherUserPreferences = new UserPreferences();
        anotherUserPreferences.setUserId(UUID.randomUUID());
        List<UserPreferences> allPreferences = Arrays.asList(userPreferences, anotherUserPreferences);
        
        when(userPreferencesRepository.findAll()).thenReturn(allPreferences);

        
        List<UserPreferences> result = userPreferencesService.findAll();

        
        assertThat(result).isNotNull();
        assertThat(result).hasSize(2);
        assertThat(result).contains(userPreferences, anotherUserPreferences);
        verify(userPreferencesRepository).findAll();
    }

    @Test
    void testSave() {
        
        when(userPreferencesRepository.saveAndFlush(any(UserPreferences.class))).thenReturn(userPreferences);

        
        UserPreferences result = userPreferencesService.save(userId, userPreferences);

        
        assertThat(result).isNotNull();
        assertThat(result.getUserId()).isEqualTo(userId);
        verify(userPreferencesRepository).saveAndFlush(any(UserPreferences.class));
    }

    @Test
    void testUpdate() {
        
        when(userPreferencesRepository.save(any(UserPreferences.class))).thenReturn(userPreferences);

        
        UserPreferences result = userPreferencesService.update(userId, userPreferences);


        assertThat(result).isNotNull();
        assertThat(result.getUserId()).isEqualTo(userId);
        verify(userPreferencesRepository).save(any(UserPreferences.class));
    }


    @Test
    void testLinkAddressSetsAddressIdWhenAddressExists() {
        UUID addressId = UUID.randomUUID();

        when(addressRepository.existsById(addressId)).thenReturn(true);
        when(userPreferencesRepository.findByUserId(userId)).thenReturn(Optional.of(userPreferences));
        when(userPreferencesRepository.save(any(UserPreferences.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        UserPreferences result = userPreferencesService.linkAddress(userId, addressId);

        assertThat(result.getAddressId()).isEqualTo(addressId);

        ArgumentCaptor<UserPreferences> captor = ArgumentCaptor.forClass(UserPreferences.class);
        verify(userPreferencesRepository).save(captor.capture());
        assertThat(captor.getValue().getAddressId()).isEqualTo(addressId);
    }

    @Test
    void testLinkAddressFailsWhenAddressDoesNotExist() {
        UUID addressId = UUID.randomUUID();

        when(addressRepository.existsById(addressId)).thenReturn(false);

        assertThatThrownBy(() -> userPreferencesService.linkAddress(userId, addressId))
                .isInstanceOf(ResponseStatusException.class);

        verify(userPreferencesRepository, never()).save(any(UserPreferences.class));
    }

    @Test
    void testPatchTimeZoneLeavesOtherFieldsAlone() {
        when(userPreferencesRepository.findByUserId(userId)).thenReturn(Optional.of(userPreferences));
        when(userPreferencesRepository.save(any(UserPreferences.class))).thenAnswer(invocation -> invocation.getArgument(0));

        UserPreferences result = userPreferencesService.patch(userId,
                new com.solesonic.model.user.UserPreferencesPatch("America/Chicago", null, null, null));

        assertThat(result.getTimeZone()).isEqualTo("America/Chicago");
        assertThat(result.getChatSimilarityThreshold()).isEqualTo(defaultChatSimilarityThreshold);
        assertThat(result.getAtlassianAccessToken()).isNotNull();
    }

    @Test
    void testPatchRejectsInvalidTimeZone() {
        when(userPreferencesRepository.findByUserId(userId)).thenReturn(Optional.of(userPreferences));

        assertThatThrownBy(() -> userPreferencesService.patch(userId,
                new com.solesonic.model.user.UserPreferencesPatch("Not/AZone", null, null, null)))
                .isInstanceOf(ResponseStatusException.class);

        verify(userPreferencesRepository, never()).save(any(UserPreferences.class));
    }

    @Test
    void testPatchRejectsEmptyPatch() {
        assertThatThrownBy(() -> userPreferencesService.patch(userId,
                new com.solesonic.model.user.UserPreferencesPatch(null, null, null, null)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400");

        verify(userPreferencesRepository, never()).save(any(UserPreferences.class));
    }

    @Test
    void patchTurnsInChatInterestSuggestionsOffAndLeavesTheTimeZoneAlone() {
        userPreferences.setTimeZone("Europe/Paris");
        userPreferences.setInterestSuggestionsInChat(true);
        when(userPreferencesRepository.findByUserId(userId)).thenReturn(Optional.of(userPreferences));
        when(userPreferencesRepository.save(any(UserPreferences.class))).thenAnswer(invocation -> invocation.getArgument(0));

        UserPreferences result = userPreferencesService.patch(userId,
                new com.solesonic.model.user.UserPreferencesPatch(null, false, null, null));

        assertThat(result.getInterestSuggestionsInChat()).isFalse();
        assertThat(result.getTimeZone()).isEqualTo("Europe/Paris");
    }

    @Test
    void aFullUpdateWithoutTheSuggestionsFlagKeepsTheStoredValue() {
        UserPreferences stored = new UserPreferences();
        stored.setUserId(userId);
        stored.setInterestSuggestionsInChat(false);
        when(userPreferencesRepository.findByUserId(userId)).thenReturn(Optional.of(stored));
        when(userPreferencesRepository.save(any(UserPreferences.class))).thenAnswer(invocation -> invocation.getArgument(0));

        UserPreferences fromAnOlderClient = new UserPreferences();
        fromAnOlderClient.setTimeZone("America/Chicago");

        UserPreferences result = userPreferencesService.update(userId, fromAnOlderClient);

        assertThat(result.getInterestSuggestionsInChat()).isFalse();
    }

    @Test
    void aFirstSaveWithoutTheSuggestionsFlagTurnsThemOn() {
        when(userPreferencesRepository.findByUserId(userId)).thenReturn(Optional.empty());
        when(userPreferencesRepository.saveAndFlush(any(UserPreferences.class))).thenAnswer(invocation -> invocation.getArgument(0));

        UserPreferences result = userPreferencesService.save(userId, new UserPreferences());

        assertThat(result.getInterestSuggestionsInChat()).isTrue();
    }

    @Test
    void patchChangesAutoSpeakAlone() {
        userPreferences.setSpeechSpeed(1.2);
        when(userPreferencesRepository.findByUserId(userId)).thenReturn(Optional.of(userPreferences));
        when(userPreferencesRepository.save(any(UserPreferences.class))).thenAnswer(invocation -> invocation.getArgument(0));

        UserPreferences result = userPreferencesService.patch(userId,
                new com.solesonic.model.user.UserPreferencesPatch(null, null, true, null));

        assertThat(result.getAutoSpeak()).isTrue();
        assertThat(result.getSpeechSpeed()).isEqualTo(1.2);
    }

    @ParameterizedTest
    @ValueSource(doubles = {0.5, 0.9, 1.5})
    void patchChangesTheSpeechSpeedAlone(double speed) {
        userPreferences.setAutoSpeak(true);
        when(userPreferencesRepository.findByUserId(userId)).thenReturn(Optional.of(userPreferences));
        when(userPreferencesRepository.save(any(UserPreferences.class))).thenAnswer(invocation -> invocation.getArgument(0));

        UserPreferences result = userPreferencesService.patch(userId,
                new com.solesonic.model.user.UserPreferencesPatch(null, null, null, speed));

        assertThat(result.getSpeechSpeed()).isEqualTo(speed);
        assertThat(result.getAutoSpeak()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(doubles = {0.49, 1.51, 0, -1, Double.NaN})
    void aSpeechSpeedOutOfRangeIsRefused(double speed) {
        when(userPreferencesRepository.findByUserId(userId)).thenReturn(Optional.of(userPreferences));

        assertThatThrownBy(() -> userPreferencesService.patch(userId,
                new com.solesonic.model.user.UserPreferencesPatch(null, null, null, speed)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400");

        UserPreferences fullUpdate = new UserPreferences();
        fullUpdate.setSpeechSpeed(speed);

        assertThatThrownBy(() -> userPreferencesService.update(userId, fullUpdate))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400");

        verify(userPreferencesRepository, never()).save(any(UserPreferences.class));
    }

    @Test
    void aFullUpdateWithoutTheSpeechFieldsKeepsTheStoredValues() {
        UserPreferences stored = new UserPreferences();
        stored.setUserId(userId);
        stored.setAutoSpeak(true);
        stored.setSpeechSpeed(0.7);
        when(userPreferencesRepository.findByUserId(userId)).thenReturn(Optional.of(stored));
        when(userPreferencesRepository.save(any(UserPreferences.class))).thenAnswer(invocation -> invocation.getArgument(0));

        UserPreferences result = userPreferencesService.update(userId, new UserPreferences());

        assertThat(result.getAutoSpeak()).isTrue();
        assertThat(result.getSpeechSpeed()).isEqualTo(0.7);
    }

    @Test
    void aFirstSaveOrLoadHasTheSpeechDefaults() {
        when(userPreferencesRepository.findByUserId(userId)).thenReturn(Optional.empty());
        when(userPreferencesRepository.saveAndFlush(any(UserPreferences.class))).thenAnswer(invocation -> invocation.getArgument(0));

        assertThat(List.of(userPreferencesService.save(userId, new UserPreferences()), userPreferencesService.get(userId)))
                .allSatisfy(result -> {
                    assertThat(result.getAutoSpeak()).isFalse();
                    assertThat(result.getSpeechSpeed()).isEqualTo(0.9);
                });
    }

    private ZoneId zone(String saved) {
        userPreferences.setTimeZone(saved);
        when(userPreferencesRepository.findByUserId(userId)).thenReturn(Optional.of(userPreferences));

        return userPreferencesService.getZone(userId);
    }

    @Test
    void theZoneIsTheSavedOne(CapturedOutput output) {
        assertThat(zone("America/Chicago")).isEqualTo(ZoneId.of("America/Chicago"));
        assertThat(output).doesNotContain("saved time zone");
    }

    @Test
    void noSavedZoneIsEasternAndLogsNothing(CapturedOutput output) {
        assertThat(zone(null)).isEqualTo(ZoneId.of("America/New_York"));
        assertThat(zone("")).isEqualTo(ZoneId.of("America/New_York"));
        assertThat(output).doesNotContain("saved time zone");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Not/AZone", "+05:00", "Z"})
    void aSavedValueThatIsNoZoneNameIsEasternAndWarnsNamingTheUser(String saved, CapturedOutput output) {
        assertThat(zone(saved)).isEqualTo(ZoneId.of("America/New_York"));
        assertThat(output.getOut().lines().filter(line -> line.contains("WARN") && line.contains("saved time zone"))).singleElement().asString()
                .contains(userId.toString()).contains(saved);
    }

    @Test
    void theWarningCarriesNoControlCharacters(CapturedOutput output) {
        assertThat(zone("Not\nA\u001b[31mZone")).isEqualTo(ZoneId.of("America/New_York"));
        assertThat(output).contains("NotA[31mZone");
    }

    @ParameterizedTest
    @ValueSource(strings = {"+05:00", "Z", "UTC+3"})
    void patchRefusesAnOffset(String timeZone) {
        when(userPreferencesRepository.findByUserId(userId)).thenReturn(Optional.of(userPreferences));

        assertThatThrownBy(() -> userPreferencesService.patch(userId,
                new com.solesonic.model.user.UserPreferencesPatch(timeZone, null, null, null)))
                .isInstanceOf(ResponseStatusException.class);

        verify(userPreferencesRepository, never()).save(any(UserPreferences.class));
    }
}
