package com.solesonic.model.chat;

import java.util.Map;

/**
 * A card a tool showed in a chat: AG-UI's {@code ACTIVITY_SNAPSHOT}, sent as it happens and kept on the turn's assistant message, so
 * that it is there after a reload.
 *
 * @param messageId    the card's own id, in AG-UI's name for it; the same id again replaces the card
 * @param activityType what the content is, which a client picks the card by, such as {@code calendar}
 */
public record ActivitySnapshot(String messageId, String activityType, Map<String, Object> content) {
}
