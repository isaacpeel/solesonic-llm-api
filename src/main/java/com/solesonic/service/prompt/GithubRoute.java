package com.solesonic.service.prompt;

import com.solesonic.config.a2a.A2AAgentRegistry;
import com.solesonic.service.decision.DecisionModel;
import org.apache.commons.lang3.StringUtils;
import org.springaicommunity.typesafe.question.Noul;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * Whether a plain chat message asks to read or change something on GitHub, or asks about the user's own application
 * suite, which the GitHub agent is the expert on. Such a message pins the chat to that agent, which acts as the user
 * and shows a card before every change. It has no slash command (SlashCommandService).
 * <p>
 * The thresholds were set from labelled messages: GitHub requests score lowest at about 0.55 and others highest at about
 * 0.50, so measure again after changing the wording.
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

    /**
     * Asked on its own, and only when the first question says no: one question covering both made the decision model less
     * sure of plain GitHub requests (routing-calibration, 2026-12-30). A few questions about the logs of a service pass
     * too; the agent hands those back.
     */
    static final Noul SUITE_QUESTION = Noul.builder()
            .instructions("Is the user asking a question about what is in their own application suite or its "
                    + "repositories, such as the solesonic projects, or how these work?")
            .whenTrue("a question about the user's own application suite, projects, repositories or services: which "
                    + "there are, what one does or contains, how it works, how they fit or work together, which one "
                    + "handles something, or what its code, settings or documentation say, such as 'what is in my "
                    + "application suite?', 'which of my projects sends the emails?', 'what does solesonic-speech do?', "
                    + "'what port does solesonic-unleash use?' or 'how does the web repo call the backend repo?'")
            .whenFalse("anything else, such as a question about software or technology in general, a question about "
                    + "another company's product, a request to deploy a service or to look in its logs, a request about "
                    + "Jira issues, tickets, stories or tasks, a request to write something, a question about apps for a "
                    + "phone, about the assistant itself or about the user's life")
            .build();

    /**
     * Asked only of a message that would go to the GitHub agent: a deploy that names a branch or a version sounds like GitHub, but the chat
     * model has the deploy tools. On 101 messages (2026-12-30) kev rated the 16 deploy requests 0.58 or more and the others 0.39 or less.
     */
    static final Noul DEPLOY_REQUEST = Noul.builder()
            .instructions("Is the user asking to deploy one of their applications or agents, to run its deploy pipeline, or how a deploy is going?")
            .whenTrue("a request to deploy, redeploy or ship an application, service or agent to production, to run or start its "
                    + "pipeline or build, with or without a branch, or to say whether a deploy is finished, such as 'deploy the api', "
                    + "'deploy branch 1.4 of the web app', 'run the deploy pipeline for the backend', 'redeploy the news agent' or "
                    + "'did the deploy succeed?'")
            .whenFalse("anything else, such as a request to create a tag, a release, a branch or a pull request, to merge one or to "
                    + "say what changed in a branch, like 'create a release for 1.4' or 'merge #12', or a question about how deploying "
                    + "works, like 'how are my services deployed?'")
            .build();

    private final DecisionModel decisionModel;
    private final A2AAgentRegistry agentRegistry;
    private final double threshold;
    private final double suiteThreshold;
    private final double deployThreshold;
    private final String agentName;

    public GithubRoute(DecisionModel decisionModel,
                       A2AAgentRegistry agentRegistry,
                       @Value("${solesonic.decision.github-route-threshold}") double threshold,
                       @Value("${solesonic.decision.suite-route-threshold}") double suiteThreshold,
                       @Value("${solesonic.decision.deploy-threshold}") double deployThreshold,
                       @Value("${solesonic.github-agent.name}") String agentName) {
        this.decisionModel = decisionModel;
        this.agentRegistry = agentRegistry;
        this.threshold = threshold;
        this.suiteThreshold = suiteThreshold;
        this.deployThreshold = deployThreshold;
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

        Map<String, String> state = Map.of("message", message);

        boolean github = decisionModel.probability("github route", state, GITHUB_REQUEST).orElse(0.0) >= threshold
                || decisionModel.probability("suite route", state, SUITE_QUESTION).orElse(0.0) >= suiteThreshold;

        return github && decisionModel.probability("deploy request", state, DEPLOY_REQUEST).orElse(0.0) < deployThreshold;
    }
}
