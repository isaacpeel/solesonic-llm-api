package com.solesonic.service.user;

import com.solesonic.model.address.Address;
import com.solesonic.model.atlassian.auth.AtlassianAccessToken;
import com.solesonic.model.google.auth.GoogleAccessToken;
import com.solesonic.model.user.UserPreferences;
import com.solesonic.model.user.UserPreferencesPatch;
import com.solesonic.repository.AddressRepository;
import com.solesonic.repository.UserPreferencesRepository;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class UserPreferencesService {
    /** Eastern time, for a user who saved no zone. A region, so it follows the clock changes. The agents have the same default. */
    public static final ZoneId DEFAULT_TIME_ZONE = ZoneId.of("America/New_York");

    private static final boolean DEFAULT_AUTO_SPEAK = false;
    private static final double DEFAULT_SPEECH_SPEED = 0.9;
    private static final double MIN_SPEECH_SPEED = 0.5;
    private static final double MAX_SPEECH_SPEED = 1.5;

    private static final Logger log = LoggerFactory.getLogger(UserPreferencesService.class);
    private final UserPreferencesRepository userPreferencesRepository;
    private final AddressRepository addressRepository;

    @Value("${solesonic.llm.retrieval.similarity-threshold.chat}")
    private Double chatSimilarityThreshold;

    @Value("${solesonic.llm.retrieval.similarity-threshold.user}")
    private Double userSimilarityThreshold;

    @Value("${solesonic.llm.retrieval.similarity-threshold.global}")
    private Double globalSimilarityThreshold;

    @Value("${atlassian.service.account.user.id}")
    private UUID serviceAccountUserId;

    public UserPreferencesService(UserPreferencesRepository userPreferencesRepository, AddressRepository addressRepository) {
        this.userPreferencesRepository = userPreferencesRepository;
        this.addressRepository = addressRepository;
    }

    public UserPreferences get(UUID userId) {
        log.debug("Getting user preferences for user ID: {}", userId);

        UserPreferences userPreferences = userPreferencesRepository.findByUserId(userId)
                .orElseGet(() -> createDefaults(userId));

        return applyAuthenticationFlags(userPreferences);
    }

    /**
     * The first-touch path for a user with no row yet. Writes through the repository rather than
     * {@link #save(UUID, UserPreferences)} because a brand-new row has no stored tokens to
     * preserve, and routing through that method would cost a second lookup to discover as much.
     */
    private UserPreferences createDefaults(UUID userId) {
        UserPreferences newPreferences = new UserPreferences();
        newPreferences.setUserId(userId);
        newPreferences.setChatSimilarityThreshold(chatSimilarityThreshold);
        newPreferences.setUserSimilarityThreshold(userSimilarityThreshold);
        newPreferences.setGlobalSimilarityThreshold(globalSimilarityThreshold);
        newPreferences.setInterestSuggestionsInChat(true);
        newPreferences.setAutoSpeak(DEFAULT_AUTO_SPEAK);
        newPreferences.setSpeechSpeed(DEFAULT_SPEECH_SPEED);
        newPreferences.setCreated(ZonedDateTime.now());
        newPreferences.setUpdated(ZonedDateTime.now());

        return userPreferencesRepository.saveAndFlush(newPreferences);
    }

    /**
     * Populates the transient booleans the client reads. Since neither token is serialized, these
     * are the <em>only</em> signal a client has for whether an integration is connected, so every
     * method that hands a {@link UserPreferences} back has to set them — not just {@code get}.
     */
    private static UserPreferences applyAuthenticationFlags(UserPreferences userPreferences) {
        userPreferences.setAtlassianAuthentication(userPreferences.getAtlassianAccessToken() != null);
        userPreferences.setGoogleAuthentication(userPreferences.getGoogleAccessToken() != null);

        return userPreferences;
    }

    public List<UserPreferences> findAll() {
        return userPreferencesRepository.findAll();
    }

    public UserPreferences save(UUID userId, UserPreferences userPreferences) {
        log.debug("Saving user preferences");

        userPreferences.setUserId(userId);
        userPreferences.setCreated(ZonedDateTime.now());
        userPreferences.setUpdated(ZonedDateTime.now());

        keepStoredValues(userId, userPreferences);

        return applyAuthenticationFlags(userPreferencesRepository.saveAndFlush(userPreferences));
    }

    public UserPreferences update(UUID userId, UserPreferences userPreferences) {
        log.info("Updating user preferences");
        userPreferences.setUserId(userId);
        userPreferences.setUpdated(ZonedDateTime.now());

        keepStoredValues(userId, userPreferences);

        return applyAuthenticationFlags(userPreferencesRepository.save(userPreferences));
    }

    /**
     * Backs {@code PATCH /users/{userId}/preferences}. Unlike {@link #update}, which replaces the
     * whole row, only the non-null fields of the patch are applied. A {@code 400} for a patch that
     * carries no recognised field (a misspelled or stale client field name would otherwise save
     * nothing yet answer {@code 200}), for an unknown IANA time zone id and for a speech speed out of
     * range, so a bad value never reaches the column.
     */
    public UserPreferences patch(UUID userId, UserPreferencesPatch patch) {
        log.info("Patching user preferences");

        if (patch.timeZone() == null && patch.interestSuggestionsInChat() == null
                && patch.autoSpeak() == null && patch.speechSpeed() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No recognised preference fields in patch");
        }

        UserPreferences userPreferences = get(userId);

        if (patch.timeZone() != null) {
            userPreferences.setTimeZone(validTimeZone(patch.timeZone()));
        }

        if (patch.interestSuggestionsInChat() != null) {
            userPreferences.setInterestSuggestionsInChat(patch.interestSuggestionsInChat());
        }

        if (patch.autoSpeak() != null) {
            userPreferences.setAutoSpeak(patch.autoSpeak());
        }

        if (patch.speechSpeed() != null) {
            userPreferences.setSpeechSpeed(validSpeechSpeed(patch.speechSpeed()));
        }

        userPreferences.setUpdated(ZonedDateTime.now());

        return applyAuthenticationFlags(userPreferencesRepository.save(userPreferences));
    }

    private static Double validSpeechSpeed(Double speechSpeed) {
        if (!(speechSpeed >= MIN_SPEECH_SPEED && speechSpeed <= MAX_SPEECH_SPEED)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid speech speed: " + speechSpeed);
        }

        return speechSpeed;
    }

    private static String validTimeZone(String timeZone) {
        return zoneNamed(timeZone)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid time zone: " + timeZone))
                .getId();
    }

    /**
     * Backs {@code PUT /users/{userId}/preferences/{addressId}}, the one place
     * {@code UserPreferences.addressId} is ever set. A {@code 404} rather than a silent no-op if
     * the address does not exist, since a dangling foreign key would only surface later, on
     * whatever tries to resolve it through {@code AddressService}.
     */
    public UserPreferences linkAddress(UUID userId, UUID addressId) {
        log.info("Linking address {} to user {}", addressId, userId);

        if (!addressRepository.existsById(addressId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Address not found: " + addressId);
        }

        UserPreferences userPreferences = get(userId);
        userPreferences.setAddressId(addressId);
        userPreferences.setUpdated(ZonedDateTime.now());

        return applyAuthenticationFlags(userPreferencesRepository.save(userPreferences));
    }

    /**
     * {@code UserPreferences.addressId} is a plain foreign key, never a mapped relationship (see its
     * Javadoc), so resolving it to an {@link Address} goes through {@link AddressRepository} here
     * rather than through the entity. Reuses {@code findByIdAndUserId} rather than a plain
     * {@code findById} so a dangling or mismatched reference surfaces as {@code 404} instead of
     * silently returning someone else's address.
     */
    public Address getAddress(UUID userId) {
        log.debug("Getting address for user {}", userId);

        UserPreferences userPreferences = get(userId);
        UUID addressId = userPreferences.getAddressId();

        if (addressId == null) {
            return null;
        }

        return addressRepository.findByIdAndUserId(addressId, userId)
                .orElse(null);
    }

    public String getTimeZone(UUID userId) {
        log.debug("Getting time zone for user {}", userId);

        return get(userId).getTimeZone();
    }

    /**
     * The user's zone: the one they saved, or {@link #DEFAULT_TIME_ZONE}. {@code PATCH} accepts only zone names, but
     * {@code POST} and {@code PUT} store what they are sent, so a value that isn't one counts as not saved.
     */
    public ZoneId getZone(UUID userId) {
        String timeZone = getTimeZone(userId);

        if (StringUtils.isBlank(timeZone)) {
            return DEFAULT_TIME_ZONE;
        }

        return zoneNamed(timeZone).orElseGet(() -> {
            log.warn("Ignoring the saved time zone of user {}: '{}' is not a zone name", userId, timeZone.replaceAll("\\p{C}", ""));

            return DEFAULT_TIME_ZONE;
        });
    }

    /** Zone names only: a bare offset such as {@code +05:00} can't follow clock changes, and the agents don't know it. */
    private static Optional<ZoneId> zoneNamed(String timeZone) {
        return ZoneId.getAvailableZoneIds().contains(timeZone) ? Optional.of(ZoneId.of(timeZone)) : Optional.empty();
    }

    /**
     * Keeps stored tokens and settings from being wiped by a write that simply does not carry them. Since
     * neither token is serialized to the client, no round trip can ever carry them back, so this
     * is the normal case for every write arriving from {@code UserController} — not an edge one.
     * <p>
     * Reads the row through the repository rather than {@link #get(UUID)}: that method creates and
     * saves a row when none exists, which is a surprising side effect for a guard whose only job
     * is to look.
     */
    private void keepStoredValues(UUID userId, UserPreferences userPreferences) {
        boolean missingAtlassianToken = userPreferences.getAtlassianAccessToken() == null;
        boolean missingGoogleToken = userPreferences.getGoogleAccessToken() == null;
        boolean missingInterestSuggestions = userPreferences.getInterestSuggestionsInChat() == null;
        boolean missingAutoSpeak = userPreferences.getAutoSpeak() == null;
        boolean missingSpeechSpeed = userPreferences.getSpeechSpeed() == null;

        if (!missingSpeechSpeed) {
            validSpeechSpeed(userPreferences.getSpeechSpeed());
        }

        userPreferencesRepository.findByUserId(userId).ifPresent(existingPreferences -> {
            if (missingAtlassianToken) {
                userPreferences.setAtlassianAccessToken(existingPreferences.getAtlassianAccessToken());
            }

            if (missingGoogleToken) {
                userPreferences.setGoogleAccessToken(existingPreferences.getGoogleAccessToken());
            }

            if (missingInterestSuggestions) {
                userPreferences.setInterestSuggestionsInChat(existingPreferences.getInterestSuggestionsInChat());
            }

            if (missingAutoSpeak) {
                userPreferences.setAutoSpeak(existingPreferences.getAutoSpeak());
            }

            if (missingSpeechSpeed) {
                userPreferences.setSpeechSpeed(existingPreferences.getSpeechSpeed());
            }
        });

        // The columns are not null: a first save without a field takes its default.
        if (userPreferences.getInterestSuggestionsInChat() == null) {
            userPreferences.setInterestSuggestionsInChat(true);
        }

        if (userPreferences.getAutoSpeak() == null) {
            userPreferences.setAutoSpeak(DEFAULT_AUTO_SPEAK);
        }

        if (userPreferences.getSpeechSpeed() == null) {
            userPreferences.setSpeechSpeed(DEFAULT_SPEECH_SPEED);
        }
    }

    public void save(UUID userId, AtlassianAccessToken atlassianAccessToken) {
        log.info("Saving atlassian access token");

        AtlassianAccessToken newToken = AtlassianAccessToken.from(atlassianAccessToken)
                .created(ZonedDateTime.now())
                .updated(ZonedDateTime.now())
                .build();

        UserPreferences userPreferences = get(userId);
        userPreferences.setAtlassianAccessToken(newToken);
        save(userId, userPreferences);
    }

    public void update(UUID userId, AtlassianAccessToken atlassianAccessToken) {
        log.debug("Updating atlassian access token");

        UserPreferences userPreferences = get(userId);

        AtlassianAccessToken updatedToken = AtlassianAccessToken.from(atlassianAccessToken)
                .updated(ZonedDateTime.now())
                .build();

        userPreferences.setAtlassianAccessToken(updatedToken);

        update(userId, userPreferences);
    }

    public void save(UUID userId, GoogleAccessToken googleAccessToken) {
        log.info("Saving google access token");

        UserPreferences userPreferences = get(userId);
        userPreferences.setGoogleAccessToken(googleAccessToken);

        save(userId, userPreferences);
    }

    public void update(UUID userId, GoogleAccessToken googleAccessToken) {
        log.debug("Updating google access token");

        UserPreferences userPreferences = get(userId);

        GoogleAccessToken updatedToken = GoogleAccessToken.from(googleAccessToken)
                .updated(ZonedDateTime.now())
                .build();

        userPreferences.setGoogleAccessToken(updatedToken);

        update(userId, userPreferences);
    }

    /**
     * Forgets a user's Google grant. Goes straight to the repository rather than through
     * {@link #update(UUID, UserPreferences)}, whose null-token guard exists to stop an unrelated
     * preferences update from wiping a token — and would therefore restore the very token this is
     * trying to remove.
     */
    public void clearGoogleAccessToken(UUID userId) {
        log.info("Clearing google access token");

        UserPreferences userPreferences = get(userId);
        userPreferences.setGoogleAccessToken(null);
        userPreferences.setGoogleAuthentication(false);
        userPreferences.setUpdated(ZonedDateTime.now());

        userPreferencesRepository.save(userPreferences);
    }

    public UserPreferences serviceAccount() {
        return get(serviceAccountUserId);
    }
}
