package com.solesonic.service.routing;

import com.solesonic.model.prompt.SlashCommand;
import org.jspecify.annotations.Nullable;

import java.util.Set;
import java.util.UUID;

/**
 * What the router knows of a message.
 *
 * @param message       the user's own words; may be blank when only files or a command were sent
 * @param attachmentIds the message's own files
 * @param command       the slash command it was sent with, or null
 * @param shared        whether it belongs to a conversation of several users
 */
public record RoutingTurn(UUID chatId, UUID userId, String message, Set<UUID> attachmentIds, @Nullable SlashCommand command, boolean shared) {

    public RoutingTurn {
        message = message == null ? "" : message;
        attachmentIds = attachmentIds == null ? Set.of() : Set.copyOf(attachmentIds);
    }
}
