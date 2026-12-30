package com.solesonic.api.flags;

import com.solesonic.model.flags.FeatureFlagState;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.flags.FeatureFlags;
import com.solesonic.service.flags.FlagContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The value of any Unleash flag for the signed-in user, so the UI needs neither access to Unleash nor a token for it.
 * Flags are evaluated in memory, so this is cheap to poll. An unknown flag is off.
 */
@RestController
@RequestMapping("/feature-flags")
public class FeatureFlagController {
    private final FeatureFlags featureFlags;
    private final UserRequestContext userRequestContext;

    public FeatureFlagController(FeatureFlags featureFlags, UserRequestContext userRequestContext) {
        this.featureFlags = featureFlags;
        this.userRequestContext = userRequestContext;
    }

    @GetMapping("/{name}")
    public FeatureFlagState featureFlag(@PathVariable String name) {
        FlagContext flagContext = FlagContext.forUser(userRequestContext.getUserId());

        return new FeatureFlagState(name, featureFlags.enabled(name, flagContext));
    }
}
