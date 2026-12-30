package com.solesonic.config.flags;

import com.solesonic.service.flags.FeatureFlags;
import com.solesonic.service.flags.UnleashFeatureFlags;
import io.getunleash.DefaultUnleash;
import io.getunleash.util.UnleashConfig;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/**
 * Builds {@link FeatureFlags}: Unleash when {@code solesonic.flags.unleash.url} is set, otherwise every
 * flag is off (tests and local runs without Unleash).
 * <p>
 * Startup never waits on Unleash: the first fetch happens in the background, the backup file answers until it does,
 * and with neither every flag is off.
 */
@Configuration
public class FeatureFlagConfig {
    private static final Logger log = LoggerFactory.getLogger(FeatureFlagConfig.class);

    @Bean
    public FeatureFlagSettings featureFlagSettings(@Value("${solesonic.flags.unleash.url:}") String unleashUrl,
                                                   @Value("${solesonic.flags.unleash.api-token:}") String apiToken,
                                                   @Value("${solesonic.flags.unleash.app-name}") String appName,
                                                   @Value("${solesonic.flags.unleash.environment}") String environment,
                                                   @Value("${solesonic.flags.unleash.fetch-interval}") Duration fetchInterval,
                                                   @Value("${solesonic.flags.unleash.backup-file}") String backupFile) {
        if (StringUtils.isNotBlank(unleashUrl) && StringUtils.isBlank(apiToken)) {
            throw new IllegalStateException("UNLEASH_API_TOKEN must be set when UNLEASH_URL is");
        }

        if (fetchInterval.toSeconds() < 1) {
            throw new IllegalStateException("UNLEASH_FETCH_INTERVAL must be at least one second");
        }

        return new FeatureFlagSettings(unleashUrl, apiToken, appName, environment, fetchInterval, backupFile);
    }

    @Bean
    public FeatureFlags featureFlags(FeatureFlagSettings settings) {
        if (!settings.unleashEnabled()) {
            log.info("Unleash is off (no UNLEASH_URL): every flag is off");

            return (_, _) -> false;
        }

        createBackupDirectory(settings.backupFile());

        UnleashConfig unleashConfig = UnleashConfig.builder()
                .appName(settings.appName())
                .instanceId(settings.appName())
                .environment(settings.environment())
                .unleashAPI(settings.unleashUrl())
                .apiKey(settings.apiToken())
                .fetchTogglesInterval(settings.fetchInterval().toSeconds())
                .synchronousFetchOnInitialisation(false)
                .backupFile(settings.backupFile())
                .subscriber(new UnleashEventLogger())
                .build();

        log.info("Unleash flags from {} ({} environment), refreshed every {}", URI.create(settings.unleashUrl()).getHost(),
                settings.environment(), settings.fetchInterval());

        return new UnleashFeatureFlags(new DefaultUnleash(unleashConfig), settings.appName(), settings.environment());
    }

    /**
     * A missing directory would only cost the backup, which the SDK reports and carries on without.
     */
    private static void createBackupDirectory(String backupFile) {
        Path parent = Path.of(backupFile).toAbsolutePath().getParent();

        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (Exception exception) {
            log.warn("Could not create the Unleash backup directory {}: {}", parent, exception.getMessage());
        }
    }
}
