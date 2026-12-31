package com.solesonic.service.chat.events;

import com.solesonic.model.chat.ActivitySnapshot;
import com.solesonic.service.chat.TurnToolCalls;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.UUID;

/**
 * Shows a tool's result as a card in the chat its turn belongs to. The content is what the tool got, never what the model says it got.
 */
@Component
public class ActivityCards {
    private static final Logger log = LoggerFactory.getLogger(ActivityCards.class);

    public static final String ACTIVITY = "activity";

    /** Waited for, so that the card is ahead of the reply; bounded, because the tool call waits on it. */
    private static final Duration PUBLISH_TIMEOUT = Duration.ofSeconds(2);

    private final SideChannelPublisher sideChannelPublisher;
    private final TurnToolCalls turnToolCalls;
    private final JsonMapper jsonMapper;

    public ActivityCards(SideChannelPublisher sideChannelPublisher, TurnToolCalls turnToolCalls, JsonMapper jsonMapper) {
        this.sideChannelPublisher = sideChannelPublisher;
        this.turnToolCalls = turnToolCalls;
        this.jsonMapper = jsonMapper;
    }

    /** Whether the chat's running turn has already finished another tool call. */
    public boolean followsAnotherTool(UUID chatId) {
        return turnToolCalls.hasFinished(chatId);
    }

    /** A card that can't be sent now is still on the finished message. */
    public void show(UUID chatId, String activityType, Object content) {
        ActivitySnapshot activity = new ActivitySnapshot(UUID.randomUUID().toString(), activityType,
                jsonMapper.convertValue(content, new TypeReference<>() {
                }));

        turnToolCalls.recordActivity(chatId, activity);

        try {
            sideChannelPublisher.publish(chatId, ACTIVITY, activity).block(PUBLISH_TIMEOUT);
        } catch (RuntimeException exception) {
            log.warn("Could not show a {} card in chat {} yet: {}", activityType, chatId, exception.getClass().getSimpleName());
        }
    }
}
