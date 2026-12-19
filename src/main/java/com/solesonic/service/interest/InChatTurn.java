package com.solesonic.service.interest;

import org.springframework.security.core.Authentication;

import java.util.UUID;

/**
 * One turn of a user's own conversation, as the in-chat offer funnel reads it.
 *
 * @param userMessageId  the message this turn saved
 * @param authentication the caller's, for the authority an agent needs; read once, off the request thread
 */
public record InChatTurn(UUID userId, UUID chatId, UUID userMessageId, Authentication authentication) {
}
