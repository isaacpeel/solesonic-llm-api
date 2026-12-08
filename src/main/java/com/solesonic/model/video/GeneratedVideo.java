package com.solesonic.model.video;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

import java.time.ZonedDateTime;
import java.util.UUID;

/**
 * A video requested from the video service, from the moment the job is accepted. The row is polled
 * until the job ends; the finished MP4 lives on local disk, named by {@link #id}, never in the table.
 */
@SuppressWarnings("unused")
@Entity
public class GeneratedVideo {
    @Id
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    private UUID userId;

    /**
     * The conversation it was made in, or null for one made outside a chat.
     */
    private UUID chatId;

    /**
     * The assistant turn it belongs to. Null until that message is written: a video requested mid-turn exists before its message does.
     */
    private UUID chatMessageId;

    /**
     * A display name the owner has set, distinct from {@link #prompt}. Null until renamed.
     */
    private String name;

    @Column(columnDefinition = "TEXT")
    private String prompt;

    @Column(columnDefinition = "TEXT")
    private String revisedPrompt;

    private String model;

    /**
     * LiteLLM's id for the video; status and content are fetched with it.
     */
    private String providerVideoId;

    /**
     * The LiteLLM session its calls are sent under: the trace id of the turn that asked for it. Null for older rows.
     */
    @Column(name = "litellm_session_id")
    private String liteLlmSessionId;

    private VideoStatus status;

    private int progress;

    @Enumerated(EnumType.STRING)
    private VideoGenerationErrorCode errorCode;

    private int seconds;

    private String size;

    private UUID referenceAttachmentId;

    private UUID referenceImageId;

    private String contentType;

    /**
     * MIME type of the thumbnail stored beside the clip; null until it is first fetched.
     */
    private String thumbnailContentType;

    private Long fileSizeBytes;

    private String sha256;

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

    public UUID getChatMessageId() {
        return chatMessageId;
    }

    public void setChatMessageId(UUID chatMessageId) {
        this.chatMessageId = chatMessageId;
    }

    public String getPrompt() {
        return prompt;
    }

    public void setPrompt(String prompt) {
        this.prompt = prompt;
    }

    public String getRevisedPrompt() {
        return revisedPrompt;
    }

    public void setRevisedPrompt(String revisedPrompt) {
        this.revisedPrompt = revisedPrompt;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public String getProviderVideoId() {
        return providerVideoId;
    }

    public void setProviderVideoId(String providerVideoId) {
        this.providerVideoId = providerVideoId;
    }

    public VideoStatus getStatus() {
        return status;
    }

    public void setStatus(VideoStatus status) {
        this.status = status;
    }

    public int getProgress() {
        return progress;
    }

    public void setProgress(int progress) {
        this.progress = progress;
    }

    public VideoGenerationErrorCode getErrorCode() {
        return errorCode;
    }

    public void setErrorCode(VideoGenerationErrorCode errorCode) {
        this.errorCode = errorCode;
    }

    public int getSeconds() {
        return seconds;
    }

    public void setSeconds(int seconds) {
        this.seconds = seconds;
    }

    public String getSize() {
        return size;
    }

    public void setSize(String size) {
        this.size = size;
    }

    public UUID getReferenceAttachmentId() {
        return referenceAttachmentId;
    }

    public void setReferenceAttachmentId(UUID referenceAttachmentId) {
        this.referenceAttachmentId = referenceAttachmentId;
    }

    public UUID getReferenceImageId() {
        return referenceImageId;
    }

    public void setReferenceImageId(UUID referenceImageId) {
        this.referenceImageId = referenceImageId;
    }

    public String getContentType() {
        return contentType;
    }

    public void setContentType(String contentType) {
        this.contentType = contentType;
    }

    public Long getFileSizeBytes() {
        return fileSizeBytes;
    }

    public void setFileSizeBytes(Long fileSizeBytes) {
        this.fileSizeBytes = fileSizeBytes;
    }

    public String getLiteLlmSessionId() {
        return liteLlmSessionId;
    }

    public void setLiteLlmSessionId(String liteLlmSessionId) {
        this.liteLlmSessionId = liteLlmSessionId;
    }

    public String getSha256() {
        return sha256;
    }

    public void setSha256(String sha256) {
        this.sha256 = sha256;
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

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getThumbnailContentType() {
        return thumbnailContentType;
    }

    public void setThumbnailContentType(String thumbnailContentType) {
        this.thumbnailContentType = thumbnailContentType;
    }
}
