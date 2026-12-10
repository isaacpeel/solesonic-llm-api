package com.solesonic.service.flags;

import com.solesonic.model.prompt.SlashCommand;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Which slash commands a user may see and run, given the flags that gate them ({@link FeatureFlag#commands()}).
 * <p>
 * The command catalog is shared and cached for everyone, so it keeps every command; this filter is applied when it is
 * read for a user. A command no flag gates is always allowed.
 */
@Component
public class FlaggedCommands {

    private final FeatureFlags featureFlags;

    public FlaggedCommands(FeatureFlags featureFlags) {
        this.featureFlags = featureFlags;
    }

    /**
     * Whether {@code flag} is on for this user in this chat, for code that gates something other than a command.
     */
    public boolean enabled(FeatureFlag flag, @Nullable UUID userId, @Nullable UUID chatId) {
        return featureFlags.enabled(flag, new FlagContext(userId, chatId));
    }

    public boolean allowed(String command, @Nullable UUID userId) {
        return FeatureFlag.gating(command)
                .map(flag -> featureFlags.enabled(flag, FlagContext.forUser(userId)))
                .orElse(true);
    }

    /**
     * {@code commands} without the ones whose flag is off for this user. Each flag is evaluated once.
     */
    public List<SlashCommand> visibleTo(List<SlashCommand> commands, @Nullable UUID userId) {
        Map<FeatureFlag, Boolean> evaluated = new EnumMap<>(FeatureFlag.class);

        return commands.stream()
                .filter(command -> FeatureFlag.gating(command.command())
                        .map(flag -> evaluated.computeIfAbsent(flag,
                                gate -> featureFlags.enabled(gate, FlagContext.forUser(userId))))
                        .orElse(true))
                .toList();
    }
}
