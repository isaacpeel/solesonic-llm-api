package com.solesonic.service.flags;

/**
 * Reads feature flags. The only place llm-api asks whether a flag is on, so the flag service behind it (Unleash
 * today) can be replaced in one class.
 * <p>
 * Never fails and never blocks on the network: flags are evaluated from an in-memory copy that is refreshed in the
 * background. A flag that cannot be evaluated is off.
 */
public interface FeatureFlags {

    /**
     * @param flagName the flag's name in Unleash; a name it doesn't know is off
     */
    boolean enabled(String flagName, FlagContext context);

    default boolean enabled(FeatureFlag flag, FlagContext context) {
        return enabled(flag.flagName(), context);
    }
}
