package com.solesonic.model.chat;

import java.util.UUID;

/**
 * The recipe card to add to the caller's catalog.
 *
 * @param chatId the conversation the card was shown in
 * @param cardId the card's own {@link ActivitySnapshot#messageId()}
 */
public record RecipeCatalogRequest(UUID chatId, String cardId) {
}
