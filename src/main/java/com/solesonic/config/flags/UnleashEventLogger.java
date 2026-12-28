package com.solesonic.config.flags;

import io.getunleash.UnleashException;
import io.getunleash.event.ClientFeaturesResponse;
import io.getunleash.event.FeatureSet;
import io.getunleash.event.UnleashReady;
import io.getunleash.event.UnleashSubscriber;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Logs what the Unleash SDK does in the background. An outage is logged once when it starts and once when it ends,
 * rather than on every refresh that fails, which would be every few seconds.
 */
class UnleashEventLogger implements UnleashSubscriber {
    private static final Logger log = LoggerFactory.getLogger(UnleashEventLogger.class);

    private final AtomicBoolean failing = new AtomicBoolean(false);

    @Override
    public void onReady(UnleashReady unleashReady) {
        log.info("Unleash flags loaded");
    }

    @Override
    public void onError(UnleashException unleashException) {
        if (failing.compareAndSet(false, true)) {
            log.warn("Unleash unreachable, keeping the last known flags: {}", unleashException.getMessage());
        } else {
            log.debug("Unleash still unreachable: {}", unleashException.getMessage());
        }
    }

    @Override
    public void togglesFetched(ClientFeaturesResponse clientFeaturesResponse) {
        if (failing.compareAndSet(true, false)) {
            log.info("Unleash reachable again, flags refreshed");
        }
    }

    @Override
    public void featuresBackupRestored(FeatureSet featureSet) {
        log.info("Unleash flags restored from the backup file until Unleash answers");
    }
}
