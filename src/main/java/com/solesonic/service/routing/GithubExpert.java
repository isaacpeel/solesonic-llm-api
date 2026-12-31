package com.solesonic.service.routing;

import java.util.List;
import java.util.Map;
import org.springaicommunity.typesafe.question.Noul;
import org.springframework.stereotype.Component;

/**
 * The GitHub agent reads and changes things on GitHub as the user, with a card before every change, and is the expert on the user's
 * own application suite. It has no slash command.
 * <p>
 * The thresholds were set from labelled messages: GitHub requests score lowest at about 0.55 and others highest at about
 * 0.50. A question about the suite is asked on its own, because one question covering both made the decision model less sure of
 * plain GitHub requests (routing-calibration, 2026-12-30); a few questions about a service's logs pass too, and the agent hands
 * those back. A deploy that names a branch or a version sounds like GitHub, but the chat model has the deploy tools: on 101
 * messages kev rated the 16 deploy requests 0.58 or more and the others 0.39 or less.
 */
@Component
class GithubExpert implements ExpertRoute {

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

    private final ChatContext chatContext;

    GithubExpert(ChatContext chatContext) {
        this.chatContext = chatContext;
    }

    @Override
    public String agentName() {
        return "github";
    }

    @Override
    public List<Intent> intents(RoutingTurn turn) {
        return List.of(Intent.match("github", GITHUB_REQUEST, 0.52), Intent.match("suite", SUITE_QUESTION, 0.55),
                Intent.veto("deploy", DEPLOY_REQUEST, 0.5));
    }

    @Override
    public Map<String, Object> context(RoutingTurn turn) {
        return chatContext.of(turn);
    }

    @Override
    public boolean offeredAsCommand() {
        return false;
    }
}
