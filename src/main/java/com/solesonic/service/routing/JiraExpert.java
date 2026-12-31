package com.solesonic.service.routing;

import java.util.List;
import java.util.Map;
import org.springaicommunity.typesafe.question.Noul;
import org.springframework.stereotype.Component;

/**
 * The Jira agent reads, creates and changes things in Jira, and plans a software feature with the user before creating its
 * issues. The chat model alone would miss many of these messages ({@link ExpertsHint}: small models under-call tools), and only the
 * agent has the approval step.
 * <p>
 * At 0.5, 35 of 37 Jira requests are routed and 1 of 39 others (76 labelled messages, 2026-12-23). Planning a feature is asked on its
 * own, whether or not the message mentions Jira: one question covering both made the decision model less sure of plain Jira
 * requests. 8 such requests scored 0.81 or more and 10 near misses 0.56 or less.
 */
@Component
class JiraExpert implements ExpertRoute {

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
                    + "this log say', a request about a GitHub pull request (PR), branch or release, such as "
                    + "'comment on PR 12', or a request about email, the calendar, the web or images")
            .build();

    static final Noul FEATURE_REQUEST = Noul.builder()
            .instructions("Is the user asking for help to plan, write up or break down a software feature or epic?")
            .whenTrue("a request to work out, write up, plan or split a feature of an app or system, or to go back to one, "
                    + "such as 'help me plan a feature for ...', 'I have an idea for a feature', 'make an epic for ...', "
                    + "'break this into stories' or 'continue my feature'")
            .whenFalse("anything else, such as a question about what features a product has, how to write a good story or "
                    + "feature request, a request to write code, or planning something that isn't software, such as a trip, "
                    + "a week or a book")
            .build();

    private final ChatContext chatContext;

    JiraExpert(ChatContext chatContext) {
        this.chatContext = chatContext;
    }

    @Override
    public String agentName() {
        return "jira";
    }

    @Override
    public List<Intent> intents(RoutingTurn turn) {
        return List.of(Intent.match("jira", JIRA_REQUEST, 0.5), Intent.match("feature", FEATURE_REQUEST, 0.7));
    }

    @Override
    public Map<String, Object> context(RoutingTurn turn) {
        return chatContext.of(turn);
    }
}
