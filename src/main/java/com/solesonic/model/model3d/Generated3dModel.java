package com.solesonic.model.model3d;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

/**
 * A printable 3D model requested from solesonic-3d-generation, from the moment the job is accepted. The row is polled until
 * the job ends; the finished files live on local disk, named by {@link #id}, never in the table.
 */
@Entity
@Table(name = "generated_3d_model")
public class Generated3dModel {
    @Id
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    private UUID userId;

    private UUID chatId;

    /**
     * The assistant turn it belongs to. Null until that message is written: a model requested mid-turn exists before its message does.
     */
    private UUID chatMessageId;

    @Enumerated(EnumType.STRING)
    private Model3dKind kind;

    /**
     * The display name its owner set. Null until renamed.
     */
    private String name;

    @Column(columnDefinition = "TEXT")
    private String prompt;

    /**
     * The 3D service's id for the job; status and files are fetched with it.
     */
    private UUID providerModelId;

    @Enumerated(EnumType.STRING)
    private Model3dStatus status;

    private int progress;

    @Enumerated(EnumType.STRING)
    private Model3dErrorCode errorCode;

    /**
     * What the 3D service said was wrong, shown in place of the text of {@link #errorCode}. Null when that text says it all.
     */
    @Column(columnDefinition = "TEXT")
    private String errorDetail;

    /**
     * The measured size along X, Y and Z as the model stands on the print bed. Null until completed.
     */
    private Double widthMm;

    private Double depthMm;

    private Double heightMm;

    /**
     * The chat attachments this model was made from or guided by; null without any.
     */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(columnDefinition = "uuid[]")
    private List<UUID> referenceAttachmentIds;

    /**
     * The earlier model this one is a change of. Null unless it is one.
     */
    private UUID previousModelId;

    /**
     * The uploaded model file this one is a change of. Null unless it is one.
     */
    private UUID sourceAttachmentId;

    private ZonedDateTime created;

    private ZonedDateTime completed;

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

    public UUID getChatId() {
        return chatId;
    }

    public void setChatId(UUID chatId) {
        this.chatId = chatId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public UUID getChatMessageId() {
        return chatMessageId;
    }

    public void setChatMessageId(UUID chatMessageId) {
        this.chatMessageId = chatMessageId;
    }

    public Model3dKind getKind() {
        return kind;
    }

    public void setKind(Model3dKind kind) {
        this.kind = kind;
    }

    public String getPrompt() {
        return prompt;
    }

    public void setPrompt(String prompt) {
        this.prompt = prompt;
    }

    public UUID getProviderModelId() {
        return providerModelId;
    }

    public void setProviderModelId(UUID providerModelId) {
        this.providerModelId = providerModelId;
    }

    public Model3dStatus getStatus() {
        return status;
    }

    public void setStatus(Model3dStatus status) {
        this.status = status;
    }

    public int getProgress() {
        return progress;
    }

    public void setProgress(int progress) {
        this.progress = progress;
    }

    public Model3dErrorCode getErrorCode() {
        return errorCode;
    }

    public void setErrorCode(Model3dErrorCode errorCode) {
        this.errorCode = errorCode;
    }

    public String getErrorDetail() {
        return errorDetail;
    }

    public void setErrorDetail(String errorDetail) {
        this.errorDetail = errorDetail;
    }

    public Double getWidthMm() {
        return widthMm;
    }

    public void setWidthMm(Double widthMm) {
        this.widthMm = widthMm;
    }

    public Double getDepthMm() {
        return depthMm;
    }

    public void setDepthMm(Double depthMm) {
        this.depthMm = depthMm;
    }

    public Double getHeightMm() {
        return heightMm;
    }

    public void setHeightMm(Double heightMm) {
        this.heightMm = heightMm;
    }

    public List<UUID> getReferenceAttachmentIds() {
        return referenceAttachmentIds;
    }

    public void setReferenceAttachmentIds(List<UUID> referenceAttachmentIds) {
        this.referenceAttachmentIds = referenceAttachmentIds;
    }

    public UUID getPreviousModelId() {
        return previousModelId;
    }

    public void setPreviousModelId(UUID previousModelId) {
        this.previousModelId = previousModelId;
    }

    public UUID getSourceAttachmentId() {
        return sourceAttachmentId;
    }

    public void setSourceAttachmentId(UUID sourceAttachmentId) {
        this.sourceAttachmentId = sourceAttachmentId;
    }

    public ZonedDateTime getCreated() {
        return created;
    }

    public void setCreated(ZonedDateTime created) {
        this.created = created;
    }

    public ZonedDateTime getCompleted() {
        return completed;
    }

    public void setCompleted(ZonedDateTime completed) {
        this.completed = completed;
    }
}
