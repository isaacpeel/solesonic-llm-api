package com.solesonic.model.scheduled;

public enum ActionKind {
    /** Delivers its text as it is; no model is called. */
    REMINDER,
    /** Runs its text as a prompt and delivers the answer. */
    PROMPT
}
