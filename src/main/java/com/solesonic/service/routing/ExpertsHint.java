package com.solesonic.service.routing;

import org.springaicommunity.typesafe.question.Noul;

/**
 * Whether a message likely needs the experts, so that the chat model can be pointed at {@code ask_experts}.
 * <p>
 * Small chat models under-call tools. On 40 labelled messages (2026-12-10) {@code small} called {@code ask_experts}
 * for 11 of the 20 that needed it, mostly searching the web instead; with the hint, for 17 of 20, and it sent no more of the
 * other 20 there. It is a hint, not a route: the chat model still chooses, so a wrong guess costs little.
 * <p>
 * Qwen4 ({@code large}, which {@code auto} routes to) ignored that hint in the system prompt for all 16 expert questions
 * of a 26-message set (2026-12-14). The firmer {@link #LINE}, appended to the user message for the model call only
 * ({@code TrailingUserNoteAdvisor}), got 16 of 16 (32 of 32 over two runs), the other 10 unchanged.
 * <p>
 * The question names every topic the orchestrator's experts cover (2026-12-28), because one about "current or specialist
 * information" missed recipes, how-tos and older titles. Update it when an expert is added. At 0.65, 114 of 116 expert messages
 * and 2 of 52 others got the hint.
 */
public final class ExpertsHint {

    public static final String LINE = "**This message needs current or specialist information. Call ask_experts first, with a "
            + "question that stands on its own, before any web search. Use web search only if the experts can't answer.**";

    static final Noul NEEDS_EXPERTS = Noul.builder()
            .instructions("Is the user asking for information, a recipe, a recommendation, a how-to or advice that one "
                    + "of these experts covers: news and current events, sports, products to buy, travel, streaming, "
                    + "movies, TV shows, video games, music, cooking and recipes, restaurants, or in-depth web research?")
            .whenTrue("a question or request one of the experts would answer, such as what is happening in the news or "
                    + "the world, how a game went, a recipe or cooking help, what to watch, play, buy or listen to, "
                    + "where to eat or go, or whether something works or is worth it")
            .whenFalse("a creative writing, naming, editing, summarizing, translation, coding, maths or picture task, "
                    + "even one that mentions an expert's topic; a joke or small talk; or a schoolbook fact or definition")
            .build();

    static final Intent INTENT = Intent.match("experts", NEEDS_EXPERTS, 0.65);

    private ExpertsHint() {
    }
}
