package com.solesonic.service.user;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.springframework.http.HttpStatus.BAD_GATEWAY;
import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.PAYLOAD_TOO_LARGE;
import static org.springframework.http.HttpStatus.UNSUPPORTED_MEDIA_TYPE;

/**
 * Validates an avatar upload and stores it as Keycloak's native {@code picture} attribute. The
 * client's crop is a convenience; enforcement is here: only raster images (png, jpeg, webp — never
 * svg) whose magic bytes match their declared type, capped so the blob that rides in every
 * userinfo response stays small.
 * <p>
 * Also the read path for <em>other</em> users' avatars (directory entries, shared-session
 * participants). Those reads go through Keycloak's admin API and return the whole user
 * representation, so they are cached briefly — avatars change rarely and a minute of staleness in
 * someone else's header chip is invisible.
 */
@Service
public class UserAvatarService {
    private static final Logger log = LoggerFactory.getLogger(UserAvatarService.class);

    static final int MAX_DECODED_BYTES = 100 * 1024;

    static final long PICTURE_CACHE_MILLIS = 60_000;

    private static final Pattern DATA_URI = Pattern.compile(
            "^data:(image/[a-z0-9.+-]+);base64,([A-Za-z0-9+/]+={0,2})$", Pattern.CASE_INSENSITIVE);

    private record CachedPicture(String picture, long expiresAtMillis) {
    }

    private final KeycloakUserClient keycloakUserClient;
    private final Map<UUID, CachedPicture> pictureCache = new ConcurrentHashMap<>();

    public UserAvatarService(KeycloakUserClient keycloakUserClient) {
        this.keycloakUserClient = keycloakUserClient;
    }

    public void setAvatar(UUID userId, String dataUri) {
        storePicture(userId, validate(dataUri));
    }

    public void removeAvatar(UUID userId) {
        storePicture(userId, null);
    }

    /**
     * A Keycloak failure (a refused write, an unreachable server) answers 502, so the UI reports
     * it instead of the global handler turning it into a 200 chat-shaped answer.
     */
    private void storePicture(UUID userId, String dataUriOrNull) {
        try {
            keycloakUserClient.updatePicture(userId, dataUriOrNull);
        } catch (RuntimeException e) {
            log.warn("Keycloak did not store the picture of user {}: {}", userId, e.getMessage());
            throw new AvatarRejectedException(BAD_GATEWAY, "The identity provider did not store the avatar");
        }

        pictureCache.remove(userId);
    }

    /**
     * @return the users that have a picture, mapped to its data URI; a missing entry means none
     * (or Keycloak could not be reached — a failure degrades to no avatar, never to an error)
     */
    public Map<UUID, String> pictures(Collection<UUID> userIds) {
        Map<UUID, String> pictures = new HashMap<>();

        for (UUID userId : userIds) {
            CachedPicture cached = pictureCache.get(userId);

            if (cached != null && cached.expiresAtMillis() > System.currentTimeMillis()) {
                if (cached.picture() != null) {
                    pictures.put(userId, cached.picture());
                }
                continue;
            }

            try {
                String picture = keycloakUserClient.findPicture(userId).orElse(null);
                pictureCache.put(userId, new CachedPicture(picture, System.currentTimeMillis() + PICTURE_CACHE_MILLIS));

                if (picture != null) {
                    pictures.put(userId, picture);
                }
            } catch (RuntimeException e) {
                log.warn("Could not read the picture of user {}: {}", userId, e.getMessage());
            }
        }

        return pictures;
    }

    /**
     * A data URI that passed validation: its type, its decoded bytes, and the normalized URI.
     */
    record ValidatedImage(String mimeType, byte[] bytes, String dataUri) {
    }

    /**
     * @return the data URI, normalized to the exact value that gets stored
     * @throws AvatarRejectedException 400 malformed, 413 too large, 415 unsupported type
     */
    static String validate(String dataUri) {
        return validateImage(dataUri, MAX_DECODED_BYTES).dataUri();
    }

    /**
     * Validates any raster image data URI against a decoded size cap: png, jpeg or webp only, magic
     * bytes matching the declared type.
     *
     * @throws AvatarRejectedException 400 malformed, 413 too large, 415 unsupported type
     */
    static ValidatedImage validateImage(String dataUri, int maxDecodedBytes) {
        if (dataUri == null || dataUri.isBlank()) {
            throw new AvatarRejectedException(BAD_REQUEST, "An avatar must be a base64 data URL");
        }

        Matcher matcher = DATA_URI.matcher(dataUri);
        if (!matcher.matches()) {
            if (dataUri.regionMatches(true, 0, "data:", 0, 5)) {
                throw new AvatarRejectedException(BAD_REQUEST, "The avatar must be a base64-encoded data URL");
            }

            throw new AvatarRejectedException(BAD_REQUEST, "An avatar must be a base64 data URL");
        }

        String mimeType = matcher.group(1).toLowerCase();
        if (!Set.of("image/png", "image/jpeg", "image/webp").contains(mimeType)) {
            throw new AvatarRejectedException(UNSUPPORTED_MEDIA_TYPE,
                    "Avatars must be png, jpeg or webp images");
        }

        String encoded = matcher.group(2);
        if (encoded.length() > maxBase64Characters(maxDecodedBytes)) {
            throw new AvatarRejectedException(PAYLOAD_TOO_LARGE,
                    "The image must be at most " + (maxDecodedBytes / 1024) + " KB");
        }

        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException e) {
            throw new AvatarRejectedException(BAD_REQUEST, "The avatar's base64 payload is malformed");
        }

        if (decoded.length > maxDecodedBytes) {
            throw new AvatarRejectedException(PAYLOAD_TOO_LARGE,
                    "The image must be at most " + (maxDecodedBytes / 1024) + " KB");
        }

        if (!magicBytesMatch(mimeType, decoded)) {
            throw new AvatarRejectedException(UNSUPPORTED_MEDIA_TYPE,
                    "The avatar's contents do not match its declared image type");
        }

        return new ValidatedImage(mimeType, decoded, "data:" + mimeType + ";base64," + encoded);
    }

    /**
     * The decoded cap plus base64 padding overhead, rounded up.
     */
    static int maxBase64Characters(int maxDecodedBytes) {
        return (maxDecodedBytes / 3 + 1) * 4;
    }

    private static boolean magicBytesMatch(String mimeType, byte[] decoded) {
        return switch (mimeType) {
            case "image/png" -> decoded.length > 8
                    && (decoded[0] & 0xFF) == 0x89 && decoded[1] == 'P' && decoded[2] == 'N' && decoded[3] == 'G'
                    && decoded[4] == 0x0D && decoded[5] == 0x0A && decoded[6] == 0x1A && decoded[7] == 0x0A;
            case "image/jpeg" -> decoded.length > 2
                    && (decoded[0] & 0xFF) == 0xFF && (decoded[1] & 0xFF) == 0xD8 && (decoded[2] & 0xFF) == 0xFF;
            case "image/webp" -> decoded.length > 12
                    && decoded[0] == 'R' && decoded[1] == 'I' && decoded[2] == 'F' && decoded[3] == 'F'
                    && decoded[8] == 'W' && decoded[9] == 'E' && decoded[10] == 'B' && decoded[11] == 'P';
            default -> false;
        };
    }
}