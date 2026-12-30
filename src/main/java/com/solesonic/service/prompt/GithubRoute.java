package com.solesonic.service.prompt;

import com.solesonic.config.a2a.A2AAgentRegistry;
import com.solesonic.service.decision.DecisionModel;
import org.apache.commons.lang3.StringUtils;
import org.springaicommunity.typesafe.question.Noul;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * Whether a plain chat message asks to read or change something on GitHub. Such a message pins the chat to the GitHub
 * agent, which acts as the user and shows a card before every change. It has no slash command (SlashCommandService).
 * <p>
 * The threshold was set from labelled messages: requests score lowest at about 0.55 and others highest at about 0.50, so
 * measure again after changing the wording.
 * <p>
 * Blocking; call it inside the turn's credential scope, which carries the user's key. No answer is no route, and
 * while the agent isn't registered the decision model isn't asked.
 */
@Service
public class GithubRoute {

    static final Noul GITHUB_REQUEST = Noul.builder()
            .instructions("Is the user asking to look up, list, review, open or change something on GitHub: their "
                    + "repositories, pull requests (PRs), branches and what changed in them, tags, releases or the state of a repository?")
            .whenTrue("a request to list the user's repositories, to create or open a pull request (PR), to show, list, review, approve, comment on or merge a "
                    + "pull request, to list, create or delete branches, tags or releases, to summarize what changed in "
                    + "a branch or version, or to say how a repository is doing, such as 'list my repos', 'what's the status of PR 12 in octo/app', "
                    + "'review https://github.com/octo/app/pull/12', 'merge #12', 'create a PR for branch 1.4', "
                    + "'summarize the changes in branch 1.4 of the web repo', 'create a branch from main', 'tag v1.2' "
                    + "or 'any open PRs?'")
            .whenFalse("anything else, such as a question about how to do something with git or GitHub or how it works, "
                    + "such as 'how do I open a pull request?', a request to write, explain or fix code pasted in the "
                    + "chat, a request about Jira issues, tickets or sprints, such as 'move ABC-12 to in review', or an "
                    + "opinion about GitHub")
            .build();

    private final DecisionModel decisionModel;
    private final A2AAgentRegistry agentRegistry;
    private final double threshold;
    private final String agentName;

    public GithubRoute(DecisionModel decisionModel,
                       A2AAgentRegistry agentRegistry,
                       @Value("${solesonic.decision.github-route-threshold}") double threshold,
                       @Value("${solesonic.github-agent.name}") String agentName) {
        this.decisionModel = decisionModel;
        this.agentRegistry = agentRegistry;
        this.threshold = threshold;
        this.agentName = agentName;
    }

    /**
     * The registered name of the agent such a message goes to.
     */
    public String agentName() {
        return agentName;
    }

    public boolean applies(String message) {
        if (StringUtils.isBlank(message) || agentRegistry.agent(agentName).isEmpty()) {
            return false;
        }

        return decisionModel.probability("github route", Map.of("message", message), GITHUB_REQUEST).orElse(0.0) >= threshold;
    }
}
