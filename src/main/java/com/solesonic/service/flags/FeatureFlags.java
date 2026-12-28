package com.solesonic.service.flags;

/**
 * Reads feature flags. The only place llm-api asks whether a flag is on, so the flag service behind it (Unleash
 * today) can be replaced in one class.
 * <p>
 * Never fails and never blocks on the network: flags are evaluated from an in-memory copy that is refreshed in the
 * background. A flag that cannot be evaluated is off.
 */
public interface FeatureFlags {

    boolean enabled(FeatureFlag flag, FlagContext context);
}
