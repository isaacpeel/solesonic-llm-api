package com.solesonic.service.flags;

import io.getunleash.Unleash;
import io.getunleash.UnleashContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Flags from Unleash. The SDK holds the flags in memory, refreshes them in the background and keeps a backup file,
 * so evaluating one is local. A flag Unleash doesn't know, or that cannot be evaluated, is off.
 */
public class UnleashFeatureFlags implements FeatureFlags, AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(UnleashFeatureFlags.class);

    private final Unleash unleash;
    private final String appName;
    private final String environment;

    public UnleashFeatureFlags(Unleash unleash, String appName, String environment) {
        this.unleash = unleash;
        this.appName = appName;
        this.environment = environment;
    }

    @Override
    public boolean enabled(FeatureFlag flag, FlagContext context) {
        try {
            boolean enabled = unleash.isEnabled(flag.flagName(), unleashContext(context), false);

            log.debug("Flag {} for user {}: {}", flag.flagName(), context.userId(), enabled);

            return enabled;
        } catch (RuntimeException exception) {
            log.warn("Flag {} could not be evaluated, treating it as off: {}", flag.flagName(), exception.getMessage());

            return false;
        }
    }

    private UnleashContext unleashContext(FlagContext context) {
        UnleashContext.Builder builder = UnleashContext.builder()
                .appName(appName)
                .environment(environment);

        if (context.userId() != null) {
            builder.userId(context.userId().toString());
        }

        if (context.chatId() != null) {
            builder.sessionId(context.chatId().toString());
        }

        return builder.build();
    }

    /**
     * Stops the background refresh and sends the last metrics.
     */
    @Override
    public void close() {
        unleash.shutdown();
    }
}
