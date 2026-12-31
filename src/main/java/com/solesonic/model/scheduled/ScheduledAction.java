package com.solesonic.model.scheduled;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.UUID;

/**
 * A reminder or a prompt that runs later, for the user who asked for it. {@code startsAt} is local time in the user's zone.
 * {@code webAllowed} and {@code gmailAllowed} record what the user's roles let them use when they last saved it, because a run has
 * no token to read roles from.
 */
@Entity
public class ScheduledAction {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    private UUID userId;

    @Enumerated(EnumType.STRING)
    private ActionKind kind;

    private String title;

    private String instructions;

    private LocalDateTime startsAt;

    @Enumerated(EnumType.STRING)
    private ActionRepeat repeats;

    @Enumerated(EnumType.STRING)
    private ActionStatus status;

    private boolean webAllowed;

    private boolean gmailAllowed;

    private ZonedDateTime nextRunAt;

    private ZonedDateTime lastRunAt;

    private UUID lastChatId;

    private int failures;

    private ZonedDateTime created;

    private ZonedDateTime updated;

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public UUID getUserId() {
        return userId;
    }

    public void setUserId(UUID userId) {
        this.userId = userId;
    }

    public ActionKind getKind() {
        return kind;
    }

    public void setKind(ActionKind kind) {
        this.kind = kind;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getInstructions() {
        return instructions;
    }

    public void setInstructions(String instructions) {
        this.instructions = instructions;
    }

    public LocalDateTime getStartsAt() {
        return startsAt;
    }

    public void setStartsAt(LocalDateTime startsAt) {
        this.startsAt = startsAt;
    }

    public ActionRepeat getRepeats() {
        return repeats;
    }

    public void setRepeats(ActionRepeat repeats) {
        this.repeats = repeats;
    }

    public ActionStatus getStatus() {
        return status;
    }

    public void setStatus(ActionStatus status) {
        this.status = status;
    }

    public boolean isWebAllowed() {
        return webAllowed;
    }

    public void setWebAllowed(boolean webAllowed) {
        this.webAllowed = webAllowed;
    }

    public boolean isGmailAllowed() {
        return gmailAllowed;
    }

    public void setGmailAllowed(boolean gmailAllowed) {
        this.gmailAllowed = gmailAllowed;
    }

    public ZonedDateTime getNextRunAt() {
        return nextRunAt;
    }

    public void setNextRunAt(ZonedDateTime nextRunAt) {
        this.nextRunAt = nextRunAt;
    }

    public ZonedDateTime getLastRunAt() {
        return lastRunAt;
    }

    public void setLastRunAt(ZonedDateTime lastRunAt) {
        this.lastRunAt = lastRunAt;
    }

    public UUID getLastChatId() {
        return lastChatId;
    }

    public void setLastChatId(UUID lastChatId) {
        this.lastChatId = lastChatId;
    }

    public int getFailures() {
        return failures;
    }

    public void setFailures(int failures) {
        this.failures = failures;
    }

    public ZonedDateTime getCreated() {
        return created;
    }

    public void setCreated(ZonedDateTime created) {
        this.created = created;
    }

    public ZonedDateTime getUpdated() {
        return updated;
    }

    public void setUpdated(ZonedDateTime updated) {
        this.updated = updated;
    }
}
