package com.solesonic.config.flags;

import com.solesonic.service.flags.FeatureFlags;
import com.solesonic.service.flags.FlagContext;
import com.solesonic.service.flags.UnleashFeatureFlags;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FeatureFlagConfigTest {

    private final FeatureFlagConfig config = new FeatureFlagConfig();

    private FeatureFlagSettings settings(String url, String token, Path backupFile) {
        return config.featureFlagSettings(url, token, "solesonic-llm-api", "production", Duration.ofSeconds(10),
                backupFile.toString());
    }

    @Test
    void withNoUrlEveryFlagIsOff(@TempDir Path directory) {
        FeatureFlagSettings settings = settings("", "", directory.resolve("backup.json"));
        FeatureFlags flags = config.featureFlags(settings);

        assertThat(settings.unleashEnabled()).isFalse();
        assertThat(flags.enabled("media-details", FlagContext.forUser(UUID.randomUUID()))).isFalse();
    }

    @Test
    void aUrlWithoutATokenIsRefused(@TempDir Path directory) {
        assertThatThrownBy(() -> settings("http://localhost:4242/flags/api", "",
                directory.resolve("backup.json")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("UNLEASH_API_TOKEN");
    }

    @Test
    void theTokenIsNotInTheSettingsDescription(@TempDir Path directory) {
        FeatureFlagSettings settings = settings("http://localhost:4242/flags/api", "default:production.secret-value",
                directory.resolve("backup.json"));

        assertThat(settings.toString()).doesNotContain("secret-value");
    }

    /**
     * A real client, with the native evaluation engine, against an Unleash that isn't there: startup doesn't wait for
     * it, and every flag is off until it answers.
     */
    @Test
    void withAnUnreachableUnleashEveryFlagIsOff(@TempDir Path directory) {
        FeatureFlagSettings settings = settings("http://127.0.0.1:9/flags/api", "default:production.test",
                directory.resolve("flags/backup.json"));

        FeatureFlags flags = config.featureFlags(settings);

        try {
            assertThat(flags).isInstanceOf(UnleashFeatureFlags.class);
            assertThat(flags.enabled("media-details", FlagContext.forUser(UUID.randomUUID()))).isFalse();
            assertThat(directory.resolve("flags")).isDirectory();
        } finally {
            ((UnleashFeatureFlags) flags).close();
        }
    }
}
