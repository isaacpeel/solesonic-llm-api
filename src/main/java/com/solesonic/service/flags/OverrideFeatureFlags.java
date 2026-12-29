package com.solesonic.service.flags;

import java.util.Map;
import java.util.stream.Collectors;

/**
 * Flags from configuration alone ({@code solesonic.flags.overrides.<flag>}), used when no Unleash URL is configured:
 * tests and local runs. A flag with no override is off.
 */
public class OverrideFeatureFlags implements FeatureFlags {

    private final Map<String, Boolean> overrides;

    public OverrideFeatureFlags(Map<FeatureFlag, Boolean> overrides) {
        this.overrides = overrides.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(override -> override.getKey().flagName(), Map.Entry::getValue));
    }

    @Override
    public boolean enabled(String flagName, FlagContext context) {
        return overrides.getOrDefault(flagName, false);
    }
}
