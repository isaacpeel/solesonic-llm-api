package com.solesonic.service.flags;

import java.util.Arrays;
import java.util.Optional;
import java.util.Set;

/**
 * Every Unleash flag llm-api itself acts on; any other can be read by name ({@code GET /feature-flags/{name}}). Each is named once, here, so a misspelt flag is a compile error; the same names
 * are defined in {@code solesonic-unleash/flags.json}, which creates them in Unleash.
 * <p>
 * A flag may gate slash commands: while it is off for a user, those commands are neither listed nor run for them,
 * and a chat pinned to one of them is released.
 */
public enum FeatureFlag {

    /**
     * The expert orchestrator: the {@code ask_experts} tool, the {@code /experts} agent command and the experts rule
     * in the system prompt.
     */
    EXPERTS_ORCHESTRATOR("experts-orchestrator", Set.of("experts", "ask_experts")),

    /**
     * The Jira expert: the pre-turn Jira route ({@code JiraRoute}), the jira agent as a handoff target and as a
     * pinned agent. While it is off for a user, a chat pinned to the jira agent is released.
     */
    JIRA_EXPERT("jira-expert", Set.of("jira"));

    private final String flagName;
    private final Set<String> commands;

    FeatureFlag(String flagName, Set<String> commands) {
        this.flagName = flagName;
        this.commands = commands;
    }

    /**
     * The flag's name in Unleash.
     */
    public String flagName() {
        return flagName;
    }

    /**
     * The slash commands this flag gates.
     */
    public Set<String> commands() {
        return commands;
    }

    /**
     * The flag that gates {@code command}, if any.
     */
    public static Optional<FeatureFlag> gating(String command) {
        return Arrays.stream(values())
                .filter(flag -> flag.commands.contains(command))
                .findFirst();
    }
}
