package com.solesonic.tools;

import com.solesonic.model.a2a.A2AActivityExtension;
import com.solesonic.service.chat.events.ActivityCards;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static com.solesonic.service.prompt.PromptService.CHAT_ID;

/**
 * {@code ask_user}: the chat model asking the user something, with answers they can click. The question is the turn's reply
 * ({@link LiveAnswer}) and the answers are a {@code question} card under it, the same one that an agent sends. The turn ends there: the
 * answer that is picked, or typed, is the user's next message.
 * <p>
 * Never offered as a slash command, nor in a shared conversation.
 */
@Component
public class AskUserTool implements LocalTool {
    private static final Logger log = LoggerFactory.getLogger(AskUserTool.class);

    public static final String ASK_USER = "ask_user";

    static final int MAX_OPTIONS = 8;
    static final int MAX_OPTION_CHARACTERS = 120;

    private static final String ASKED = "The question was asked. The user's answer is their next message.";
    /** One question at a time: answers under one of several would leave the others unanswered. */
    private static final String ASK_ALONE = "Nothing was shown, because ask_user has to be the only tool call. If you still need to ask, call it "
            + "once more by itself, with only the most important question.";
    private static final String NOT_SHOWN = "Nothing was shown. Ask the question in your reply instead.";

    private final ActivityCards activityCards;

    public AskUserTool(ActivityCards activityCards) {
        this.activityCards = activityCards;
    }

    @Tool(name = ASK_USER, description = "Asks the user a question and shows likely answers as buttons. Use it whenever you need the user to "
            + "choose, confirm or clarify something before you can go on, instead of writing the question yourself. It ends your turn, and "
            + "their answer is their next message. Ask one thing, the most important, in a single call with no other tool calls beside it. Don't use it for an offer of more help at the end of an answer, or for something you can "
            + "decide or look up yourself.")
    public String askUser(@ToolParam(description = "The whole question as the user reads it, with what they need to know to answer it.")
                          String question,
                          @ToolParam(description = "Two to five likely answers, your suggestion first. Each is short, complete and worded as the "
                                  + "user would say it, because it is sent as their message.")
                          List<String> options,
                          @ToolParam(required = false, description = "False only when no other answer makes sense. Otherwise the user can also type their own.")
                          Boolean allowOther,
                          ToolContext toolContext) {
        if (!(toolContext.getContext().get(CHAT_ID) instanceof UUID chatId)) {
            log.error("ask_user was called with no chat in the tool context; nothing asked");
            return NOT_SHOWN;
        }

        List<String> offered = options == null ? List.of() : options.stream()
                .filter(Objects::nonNull)
                .map(StringUtils::normalizeSpace)
                .filter(option -> !option.isEmpty() && option.length() <= MAX_OPTION_CHARACTERS)
                .distinct()
                .limit(MAX_OPTIONS)
                .toList();

        if (StringUtils.isBlank(question) || offered.isEmpty()) {
            return NOT_SHOWN;
        }

        LiveAnswer liveAnswer = LiveAnswer.openIn(toolContext);

        if (liveAnswer == null) {
            return ASK_ALONE;
        }

        activityCards.show(chatId, A2AActivityExtension.QUESTION, Map.of(
                "question", question.strip(),
                "options", offered,
                "other", !Boolean.FALSE.equals(allowOther)));

        liveAnswer.add(question.strip());
        //The chat model wrote it, so the reply's model and speed are its own.
        liveAnswer.finish(null);

        return ASKED;
    }
}
