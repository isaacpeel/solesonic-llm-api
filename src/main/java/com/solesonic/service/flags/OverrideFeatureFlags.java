package com.solesonic.service.flags;

import java.util.Map;

/**
 * Flags from configuration alone ({@code solesonic.flags.overrides.<flag>}), used when no Unleash URL is configured:
 * tests and local runs. A flag with no override is off.
 */
public class OverrideFeatureFlags implements FeatureFlags {

    private final Map<FeatureFlag, Boolean> overrides;

    public OverrideFeatureFlags(Map<FeatureFlag, Boolean> overrides) {
        this.overrides = Map.copyOf(overrides);
    }

    @Override
    public boolean enabled(FeatureFlag flag, FlagContext context) {
        return overrides.getOrDefault(flag, false);
    }
}
