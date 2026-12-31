package com.solesonic.service.google;

import com.solesonic.model.google.auth.GoogleAccessToken;
import com.solesonic.model.user.UserPreferences;
import com.solesonic.service.user.UserPreferencesService;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * What a user has let the app do at Google. Being connected isn't enough: a grant made before a scope was added doesn't have it, and
 * the user can untick any scope while connecting.
 */
@Component
public class GoogleAccess {
    private final UserPreferencesService userPreferencesService;

    public GoogleAccess(UserPreferencesService userPreferencesService) {
        this.userPreferencesService = userPreferencesService;
    }

    public boolean calendar(UUID userId) {
        return granted(userId, GoogleScope.CALENDAR_EVENTS);
    }

    public boolean tasks(UUID userId) {
        return granted(userId, GoogleScope.TASKS);
    }

    private boolean granted(UUID userId, String scope) {
        UserPreferences userPreferences = userPreferencesService.get(userId);
        GoogleAccessToken token = userPreferences == null ? null : userPreferences.getGoogleAccessToken();

        return token != null && List.of(StringUtils.split(StringUtils.defaultString(token.scope()))).contains(scope);
    }
}
