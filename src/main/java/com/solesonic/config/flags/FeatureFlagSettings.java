package com.solesonic.config.flags;

import com.solesonic.service.flags.FeatureFlag;
import org.apache.commons.lang3.StringUtils;

import java.time.Duration;
import java.util.Map;

/**
 * Feature flag configuration ({@code solesonic.flags.*}), validated once at startup by {@link FeatureFlagConfig}.
 *
 * @param unleashUrl    the Unleash client API, e.g. {@code http://localhost:4242/flags/api}; blank turns Unleash off
 *                      and every flag comes from {@code overrides}
 * @param apiToken      the backend token for this service; never logged
 * @param appName       how this service appears in Unleash's metrics
 * @param environment   the Unleash environment the token belongs to
 * @param fetchInterval how often flags are refreshed in the background
 * @param backupFile    where the last fetched flags are kept, so a restart while Unleash is down keeps them
 * @param overrides     flag values used when Unleash is off; a flag missing here is off
 */
public record FeatureFlagSettings(String unleashUrl,
                                  String apiToken,
                                  String appName,
                                  String environment,
                                  Duration fetchInterval,
                                  String backupFile,
                                  Map<FeatureFlag, Boolean> overrides) {

    public boolean unleashEnabled() {
        return StringUtils.isNotBlank(unleashUrl);
    }

    @Override
    public String toString() {
        return "FeatureFlagSettings[unleashUrl=" + unleashUrl + ", appName=" + appName + ", environment=" + environment
                + ", fetchInterval=" + fetchInterval + ", backupFile=" + backupFile + ", overrides=" + overrides + "]";
    }
}
