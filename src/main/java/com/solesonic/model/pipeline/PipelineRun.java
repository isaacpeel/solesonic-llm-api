package com.solesonic.model.pipeline;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** A Woodpecker run shown in a chat, as it was when last read. Only changed columns are written, so a poll can't undo a binding. */
@Entity
@DynamicUpdate
public class PipelineRun {
    private static final Set<String> ACTIVE = Set.of("created", "pending", "running", "blocked");

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    private UUID userId;

    private UUID chatId;

    /** The assistant turn it belongs to. Null until that message is written. */
    private UUID chatMessageId;

    private long repositoryId;

    private String name;

    private long runNumber;

    private String state;

    private int progress;

    private String activity;

    @Column(columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    private List<PipelineAgentState> agents;

    @Column(columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    private List<PipelineStage> stages;

    private String branch;

    private String commitSha;

    private String url;

    private ZonedDateTime started;

    private ZonedDateTime finished;

    private ZonedDateTime created;

    protected PipelineRun() {
    }

    public PipelineRun(UUID userId, UUID chatId, PipelineRunProgress latest) {
        this.userId = userId;
        this.chatId = chatId;
        this.repositoryId = latest.id();
        this.runNumber = latest.run();
        this.created = ZonedDateTime.now();
        update(latest);
    }

    public final void update(PipelineRunProgress latest) {
        name = latest.name();
        state = latest.state();
        progress = latest.progress();
        activity = latest.activity();
        agents = latest.agents();
        stages = latest.stages();
        branch = latest.branch();
        commitSha = latest.commit();
        url = latest.url();
        started = latest.createdAt();
        finished = latest.finishedAt();
    }

    public boolean isActive() {
        return ACTIVE.contains(state);
    }

    public UUID getId() {
        return id;
    }

    public long getRepositoryId() {
        return repositoryId;
    }

    public long getRunNumber() {
        return runNumber;
    }

    public PipelineRunSummary summary() {
        return new PipelineRunSummary(id, chatId, chatMessageId, repositoryId, name, runNumber, state, progress, activity, agents, stages, branch,
                commitSha, url, started, finished);
    }
}
