package com.solesonic.service.flags;

import io.getunleash.FakeUnleash;
import io.getunleash.Unleash;
import io.getunleash.UnleashContext;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FeatureFlagsTest {

    private static final String FLAG = "media-details";
    private static final UUID USER = UUID.fromString("0f5b7c1e-3a2d-4e6f-9a1b-2c3d4e5f6a7b");
    private static final UUID OTHER_USER = UUID.fromString("9e8d7c6b-5a49-4382-a1b0-c9d8e7f6a5b4");

    @Test
    void unleashDecidesTheFlag() {
        FakeUnleash fakeUnleash = new FakeUnleash();
        UnleashFeatureFlags flags = new UnleashFeatureFlags(fakeUnleash, "solesonic-llm-api", "production");

        assertThat(flags.enabled(FLAG, FlagContext.forUser(USER))).isFalse();

        fakeUnleash.enable(FLAG);
        assertThat(flags.enabled(FLAG, FlagContext.forUser(USER))).isTrue();

        fakeUnleash.disable(FLAG);
        assertThat(flags.enabled(FLAG, FlagContext.forUser(USER))).isFalse();
    }

    /**
     * Unleash targets users by the llm-api user id, so the context must carry it as {@code userId}.
     */
    @Test
    void theUserIdReachesUnleashAsTheContextUserId() {
        FakeUnleash fakeUnleash = new FakeUnleash();
        fakeUnleash.conditionallyEnable(context -> context.getUserId().filter(USER.toString()::equals).isPresent(), FLAG);
        UnleashFeatureFlags flags = new UnleashFeatureFlags(fakeUnleash, "solesonic-llm-api", "production");

        assertThat(flags.enabled(FLAG, FlagContext.forUser(USER))).isTrue();
        assertThat(flags.enabled(FLAG, FlagContext.forUser(OTHER_USER))).isFalse();
        assertThat(flags.enabled(FLAG, FlagContext.forUser(null))).isFalse();
    }

    @Test
    void aFlagThatCannotBeEvaluatedIsOff() {
        Unleash unleash = mock(Unleash.class);
        when(unleash.isEnabled(anyString(), any(UnleashContext.class), anyBoolean()))
                .thenThrow(new IllegalStateException("engine failure"));

        UnleashFeatureFlags flags = new UnleashFeatureFlags(unleash, "solesonic-llm-api", "production");

        assertThat(flags.enabled(FLAG, FlagContext.forUser(USER))).isFalse();
    }
}
