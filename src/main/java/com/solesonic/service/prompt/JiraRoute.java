package com.solesonic.service.prompt;

import com.solesonic.config.a2a.A2AAgentRegistry;
import com.solesonic.service.decision.DecisionModel;
import org.apache.commons.lang3.StringUtils;
import org.springaicommunity.typesafe.question.Noul;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * Whether a plain chat message asks to read, create or change something in Jira. Such a message is delegated to the
 * experts orchestrator with the Jira intent, which hands the conversation to the jira agent (A2AHandoffService):
 * the chat model alone would miss many of them (ExpertsHint's measurement: small under-calls tools), and only the
 * delegated route carries the agents' approval step.
 * <p>
 * Blocking; call it inside the turn's credential scope, which carries the user's key. No answer is no route, and
 * while the orchestrator or the jira agent isn't registered the decision model isn't asked.
 */
@Service
public class JiraRoute {

    static final Noul JIRA_REQUEST = Noul.builder()
            .instructions("Is the user asking to read, create or change anything in Jira: issues, tickets, stories, "
                    + "bugs, epics, boards, sprints, the backlog, statuses, assignees, comments or attachments?")
            .whenTrue("a request to create, find, count, list, show, move, assign, comment on, link, close or delete "
                    + "Jira issues, or to attach files to one, list its files or remove one, whatever the issue is about, "
                    + "such as 'create a story in jira for a feature that ...', 'mark ABC-123 as done', 'set ABC-123 to in progress', 'who is ABC-123 assigned to', "
                    + "'find issue 123', 'add this screenshot to ABC-123', 'remove trace.log from ABC-123' or 'what is "
                    + "left in the sprint'")
            .whenFalse("anything else, such as a question about how Jira works, an opinion about Jira, writing or "
                    + "debugging code that uses Jira, a question about a file that names no issue, such as 'what does "
                    + "this log say', or a request about email, the calendar, the web or images")
            .build();

    private final DecisionModel decisionModel;
    private final A2AAgentRegistry agentRegistry;
    private final double threshold;
    private final String orchestratorName;
    private final String agentName;

    public JiraRoute(DecisionModel decisionModel,
                     A2AAgentRegistry agentRegistry,
                     @Value("${solesonic.decision.jira-route-threshold}") double threshold,
                     @Value("${solesonic.jira-agent.orchestrator}") String orchestratorName,
                     @Value("${solesonic.jira-agent.name}") String agentName) {
        this.decisionModel = decisionModel;
        this.agentRegistry = agentRegistry;
        this.threshold = threshold;
        this.orchestratorName = orchestratorName;
        this.agentName = agentName;
    }

    /**
     * The registered name of the orchestrator a Jira message is delegated to.
     */
    public String orchestratorName() {
        return orchestratorName;
    }

    /**
     * The registered name of the jira agent, the intent the orchestrator is told.
     */
    public String agentName() {
        return agentName;
    }

    public boolean applies(String message) {
        if (StringUtils.isBlank(message) || agentRegistry.agent(orchestratorName).isEmpty()
                || agentRegistry.agent(agentName).isEmpty()) {
            return false;
        }

        return decisionModel.probability("jira route", Map.of("message", message), JIRA_REQUEST).orElse(0.0) >= threshold;
    }
}
