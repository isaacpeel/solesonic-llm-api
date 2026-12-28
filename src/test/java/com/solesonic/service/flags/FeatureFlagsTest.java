package com.solesonic.service.flags;

import com.solesonic.model.prompt.AgentSlashCommand;
import com.solesonic.model.prompt.SlashCommand;
import io.getunleash.FakeUnleash;
import io.getunleash.Unleash;
import io.getunleash.UnleashContext;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FeatureFlagsTest {

    private static final UUID USER = UUID.fromString("0f5b7c1e-3a2d-4e6f-9a1b-2c3d4e5f6a7b");
    private static final UUID OTHER_USER = UUID.fromString("9e8d7c6b-5a49-4382-a1b0-c9d8e7f6a5b4");

    // ---- FeatureFlag

    @Test
    void theExpertsCommandsAreGatedByTheOrchestratorFlag() {
        assertThat(FeatureFlag.gating("experts")).contains(FeatureFlag.EXPERTS_ORCHESTRATOR);
        assertThat(FeatureFlag.gating("ask_experts")).contains(FeatureFlag.EXPERTS_ORCHESTRATOR);
        assertThat(FeatureFlag.EXPERTS_ORCHESTRATOR.flagName()).isEqualTo("experts-orchestrator");
    }

    @Test
    void aCommandNoFlagGatesHasNoFlag() {
        assertThat(FeatureFlag.gating("logs")).isEqualTo(Optional.empty());
    }

    // ---- OverrideFeatureFlags

    @Test
    void anOverrideDecidesTheFlagAndAMissingOneIsOff() {
        FlagContext context = FlagContext.forUser(USER);

        assertThat(new OverrideFeatureFlags(Map.of(FeatureFlag.EXPERTS_ORCHESTRATOR, true))
                .enabled(FeatureFlag.EXPERTS_ORCHESTRATOR, context)).isTrue();
        assertThat(new OverrideFeatureFlags(Map.of(FeatureFlag.EXPERTS_ORCHESTRATOR, false))
                .enabled(FeatureFlag.EXPERTS_ORCHESTRATOR, context)).isFalse();
        assertThat(new OverrideFeatureFlags(Map.of())
                .enabled(FeatureFlag.EXPERTS_ORCHESTRATOR, context)).isFalse();
    }

    // ---- UnleashFeatureFlags

    @Test
    void unleashDecidesTheFlag() {
        FakeUnleash fakeUnleash = new FakeUnleash();
        UnleashFeatureFlags flags = new UnleashFeatureFlags(fakeUnleash, "solesonic-llm-api", "production");

        assertThat(flags.enabled(FeatureFlag.EXPERTS_ORCHESTRATOR, FlagContext.forUser(USER))).isFalse();

        fakeUnleash.enable("experts-orchestrator");
        assertThat(flags.enabled(FeatureFlag.EXPERTS_ORCHESTRATOR, FlagContext.forUser(USER))).isTrue();

        fakeUnleash.disable("experts-orchestrator");
        assertThat(flags.enabled(FeatureFlag.EXPERTS_ORCHESTRATOR, FlagContext.forUser(USER))).isFalse();
    }

    /**
     * Unleash targets users by the llm-api user id, so the context must carry it as {@code userId}.
     */
    @Test
    void theUserIdReachesUnleashAsTheContextUserId() {
        FakeUnleash fakeUnleash = new FakeUnleash();
        fakeUnleash.conditionallyEnable(context -> context.getUserId().filter(USER.toString()::equals).isPresent(),
                "experts-orchestrator");
        UnleashFeatureFlags flags = new UnleashFeatureFlags(fakeUnleash, "solesonic-llm-api", "production");

        assertThat(flags.enabled(FeatureFlag.EXPERTS_ORCHESTRATOR, FlagContext.forUser(USER))).isTrue();
        assertThat(flags.enabled(FeatureFlag.EXPERTS_ORCHESTRATOR, FlagContext.forUser(OTHER_USER))).isFalse();
        assertThat(flags.enabled(FeatureFlag.EXPERTS_ORCHESTRATOR, FlagContext.forUser(null))).isFalse();
    }

    @Test
    void aFlagThatCannotBeEvaluatedIsOff() {
        Unleash unleash = mock(Unleash.class);
        when(unleash.isEnabled(anyString(), any(UnleashContext.class), anyBoolean()))
                .thenThrow(new IllegalStateException("engine failure"));

        UnleashFeatureFlags flags = new UnleashFeatureFlags(unleash, "solesonic-llm-api", "production");

        assertThat(flags.enabled(FeatureFlag.EXPERTS_ORCHESTRATOR, FlagContext.forUser(USER))).isFalse();
    }

    // ---- FlaggedCommands

    private static final SlashCommand EXPERTS = new AgentSlashCommand("experts", "experts", "Ask the experts");
    private static final SlashCommand LOGS = new AgentSlashCommand("logs", "logs", "Log analyst");

    @Test
    void aCommandWhoseFlagIsOffIsHiddenAndRefused() {
        FlaggedCommands flaggedCommands = new FlaggedCommands(new OverrideFeatureFlags(Map.of()));

        assertThat(flaggedCommands.visibleTo(List.of(EXPERTS, LOGS), USER)).containsExactly(LOGS);
        assertThat(flaggedCommands.allowed("experts", USER)).isFalse();
        assertThat(flaggedCommands.allowed("logs", USER)).isTrue();
    }

    @Test
    void aCommandWhoseFlagIsOnIsListedAndAllowed() {
        FlaggedCommands flaggedCommands = new FlaggedCommands(
                new OverrideFeatureFlags(Map.of(FeatureFlag.EXPERTS_ORCHESTRATOR, true)));

        assertThat(flaggedCommands.visibleTo(List.of(EXPERTS, LOGS), USER)).containsExactly(EXPERTS, LOGS);
        assertThat(flaggedCommands.allowed("experts", USER)).isTrue();
    }

    @Test
    void eachFlagIsEvaluatedOncePerListing() {
        AtomicInteger evaluations = new AtomicInteger();
        FeatureFlags countingFlags = (flag, context) -> {
            evaluations.incrementAndGet();
            return true;
        };
        SlashCommand askExperts = new AgentSlashCommand("ask_experts", "ask_experts", "Ask the experts");

        new FlaggedCommands(countingFlags).visibleTo(List.of(EXPERTS, askExperts, LOGS), USER);

        assertThat(evaluations).hasValue(1);
    }
}
