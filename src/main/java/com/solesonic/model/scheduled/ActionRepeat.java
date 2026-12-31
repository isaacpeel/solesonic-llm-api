package com.solesonic.model.scheduled;

public enum ActionRepeat {
    ONCE("Once"),
    DAILY("Every day"),
    WEEKDAYS("Every weekday"),
    WEEKLY("Every week"),
    MONTHLY("Every month");

    private final String label;

    ActionRepeat(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
