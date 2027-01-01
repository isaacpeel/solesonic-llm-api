package com.solesonic.service.routing;

import java.util.List;
import org.springaicommunity.typesafe.question.Noul;
import org.springframework.stereotype.Component;

/**
 * The network agent reads what was collected from the home network: devices, their owners, traffic and the sites they used. The
 * chat model has no tool for any of it, and looked through the user's email instead.
 * <p>
 * Devices and what people did online are asked about separately, because one question covering both missed the second. On
 * 112 labelled messages (2027-01-01) 45 of the 48 network questions were routed here and 1 of the 64 others: "how do I check
 * which sites my kids visit?".
 */
@Component
class NetworkExpert implements ExpertRoute {

    static final Noul HOME_NETWORK = Noul.builder()
            .instructions("Is the user asking about the state or history of their own home network: which devices are on "
                    + "it, who owns them, when they connected, or how much data they used?")
            .whenTrue("a question about the devices or connections on the user's own network, such as 'any new devices on the "
                    + "network?', 'which devices does Sam own?', 'which access point is the laptop on?', "
                    + "'who used the most bandwidth this week?', 'is the printer online?', 'when did Alex's phone connect?', "
                    + "'what is the TV talking to?' or 'were any connections blocked?'")
            .whenFalse("anything else, such as a how-to question, like 'how do I see what is on my router?', how networking or "
                    + "Wi-Fi works or is set up, why Wi-Fi is slow, which router to buy, TV networks, social networks, road "
                    + "traffic, or an application's logs, errors or deploys")
            .build();

    static final Noul ONLINE_ACTIVITY = Noul.builder()
            .instructions("Is the user asking to see what a person, a device or the household did online: their "
                    + "traffic, their activity, or the websites, domains and apps they used?")
            .whenTrue("a request to look up someone's traffic, activity or browsing, such as 'show me all activity from Alex "
                    + "today', 'all traffic for Sam last week', 'what sites did Sam visit last night?', 'was anyone "
                    + "on Instagram this morning?', 'top domains today' or 'show me access to gambling sites this month'")
            .whenFalse("anything else, such as a person's email, calendar, plans, messages, Jira issues or pull requests, a "
                    + "gift or a show for someone, road traffic, visitors to the user's own website, how to block a "
                    + "site, what was said in this chat, or the news")
            .build();

    @Override
    public String agentName() {
        return "network";
    }

    /**
     * None for a message with a file, which the agent can't read.
     */
    @Override
    public List<Intent> intents(RoutingTurn turn) {
        return turn.attachmentIds().isEmpty() ? List.of(Intent.match("network", HOME_NETWORK, 0.4),
                Intent.match("activity", ONLINE_ACTIVITY, 0.4)) : List.of();
    }
}
