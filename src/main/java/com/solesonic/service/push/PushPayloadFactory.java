package com.solesonic.service.push;

import com.solesonic.model.push.PushAction;
import com.solesonic.model.push.PushEvent;
import com.solesonic.model.push.PushPayload;
import com.solesonic.model.push.PushPayloadType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

/**
 * Builds every push payload from fixed strings and ids alone. A push passes through Google's relay
 * and lands on a lock screen, so no chat title, message text, tool data or interest topic is ever put
 * in one.
 */
@Component
public class PushPayloadFactory {
    public static final int VERSION = 1;

    private static final String TURN_FINISHED_BODY = "Your reply is ready";
    private static final String TURN_FAILED_BODY = "Your request couldn't be completed";
    private static final String VIDEO_READY_BODY = "Your video is ready";
    private static final String MODEL_3D_READY_BODY = "Your 3D model is ready";
    private static final String ELICITATION_WAITING_BODY = "A tool is waiting for your answer";
    private static final String INTEREST_OFFER_BODY = "I can keep you posted on something you're interested in";
    private static final String INTEREST_UPDATE_BODY = "There's news on one of your interests";
    private static final String JOB_UPDATE_BODY = "There are new job matches";
    private static final String AGENT_UPDATE_BODY = "An agent has an update for you";
    private static final String SESSION_INVITE_BODY = "You've been invited to a shared session";
    private static final String SESSION_TURN_BODY = "It's your turn";
    private static final String SESSION_STARTED_BODY = "Your shared session has started";
    private static final String SHARED_CHAT_MESSAGE_BODY = "New message in a shared chat";
    private static final String REMINDER_BODY = "You have a reminder";
    private static final String SCHEDULED_ACTION_BODY = "A scheduled action has run";
    private static final String TEST_BODY = "Notifications are working";
    private static final String TEST_URL = "/settings/notifications";
    private static final String TEST_TAG = "test";

    private static final List<PushAction> INTEREST_OFFER_ACTIONS = List.of(
            new PushAction("enable", "Enable"),
            new PushAction("dismiss", "Not now"));

    private final JsonMapper jsonMapper;
    private final Clock clock;
    private final String botName;

    public PushPayloadFactory(JsonMapper jsonMapper, Clock clock, @Value("${solesonic.llm.bot.name}") String botName) {
        this.jsonMapper = jsonMapper;
        this.clock = clock;
        this.botName = botName;
    }

    public byte[] forEvent(PushEvent pushEvent) {
        PushPayload pushPayload = switch (pushEvent) {
            case PushEvent.TurnFinished turnFinished ->
                    payload(PushPayloadType.TURN_FINISHED, TURN_FINISHED_BODY, chatUrl(turnFinished.chatId()), chatTag(turnFinished.chatId()));
            case PushEvent.VideoReady videoReady ->
                    payload(PushPayloadType.VIDEO_READY, VIDEO_READY_BODY, chatUrl(videoReady.chatId()), chatTag(videoReady.chatId()));
            case PushEvent.Model3dReady model3dReady ->
                    payload(PushPayloadType.MODEL_3D_READY, MODEL_3D_READY_BODY, chatUrl(model3dReady.chatId()), chatTag(model3dReady.chatId()));
            case PushEvent.ScheduledActionRan ran ->
                    payload(ran.reminder() ? PushPayloadType.REMINDER : PushPayloadType.SCHEDULED_ACTION,
                            ran.reminder() ? REMINDER_BODY : SCHEDULED_ACTION_BODY, chatUrl(ran.chatId()), chatTag(ran.chatId()));
            case PushEvent.TurnFailed turnFailed ->
                    payload(PushPayloadType.TURN_FAILED, TURN_FAILED_BODY, chatUrl(turnFailed.chatId()), chatTag(turnFailed.chatId()));
            case PushEvent.ElicitationWaiting elicitationWaiting ->
                    payload(PushPayloadType.ELICITATION_WAITING, ELICITATION_WAITING_BODY, chatUrl(elicitationWaiting.chatId()),
                            "elicitation:" + elicitationWaiting.elicitationId());
            case PushEvent.InterestOffered interestOffered ->
                    payload(PushPayloadType.INTEREST_OFFER, INTEREST_OFFER_BODY, "/interests/offers/" + interestOffered.offerId(),
                            "interest-offer:" + interestOffered.offerId(), INTEREST_OFFER_ACTIONS);
            case PushEvent.InterestUpdated interestUpdated ->
                    payload(PushPayloadType.INTEREST_UPDATE, INTEREST_UPDATE_BODY, chatUrl(interestUpdated.chatId()),
                            "interest:" + interestUpdated.agentId());
            case PushEvent.AgentUpdated agentUpdated ->
                    payload(PushPayloadType.AGENT_UPDATE, "jobs".equals(agentUpdated.agent()) ? JOB_UPDATE_BODY : AGENT_UPDATE_BODY,
                            chatUrl(agentUpdated.chatId()), chatTag(agentUpdated.chatId()));
            case PushEvent.SessionInvited sessionInvited ->
                    payload(PushPayloadType.SESSION_INVITE, SESSION_INVITE_BODY, "/shared-sessions/invites/" + sessionInvited.inviteId(),
                            "session-invite:" + sessionInvited.inviteId());
            case PushEvent.SessionTurn sessionTurn ->
                    payload(PushPayloadType.SESSION_TURN, SESSION_TURN_BODY, sessionUrl(sessionTurn.sessionId()), sessionTag(sessionTurn.sessionId()));
            case PushEvent.SessionStarted sessionStarted ->
                    payload(PushPayloadType.SESSION_STARTED, SESSION_STARTED_BODY, sessionUrl(sessionStarted.sessionId()),
                            sessionTag(sessionStarted.sessionId()));
            case PushEvent.SharedChatMessage sharedChatMessage -> new PushPayload(VERSION, PushPayloadType.SHARED_CHAT_MESSAGE, botName,
                    SHARED_CHAT_MESSAGE_BODY, sessionUrl(sharedChatMessage.sessionId()), sessionTag(sharedChatMessage.sessionId()),
                    DateTimeFormatter.ISO_INSTANT.format(clock.instant()), List.of(), sharedChatMessage.sessionId(), sharedChatMessage.chatId());
        };

        return jsonMapper.writeValueAsBytes(pushPayload);
    }

    public byte[] test() {
        return jsonMapper.writeValueAsBytes(payload(PushPayloadType.TEST, TEST_BODY, TEST_URL, TEST_TAG));
    }

    private PushPayload payload(PushPayloadType type, String body, String url, String tag) {
        return payload(type, body, url, tag, List.of());
    }

    private PushPayload payload(PushPayloadType type, String body, String url, String tag, List<PushAction> actions) {
        return new PushPayload(VERSION, type, botName, body, url, tag, DateTimeFormatter.ISO_INSTANT.format(clock.instant()), actions);
    }

    private static String chatUrl(UUID chatId) {
        return "/chat/" + chatId;
    }

    private static String chatTag(UUID chatId) {
        return "chat:" + chatId;
    }

    private static String sessionUrl(UUID sessionId) {
        return "/shared-sessions/" + sessionId;
    }

    private static String sessionTag(UUID sessionId) {
        return "session:" + sessionId;
    }
}
