package com.solesonic.model.chat.history;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.solesonic.model.chat.ModelCallMetadata;
import com.solesonic.model.chat.ResponseMetadata;
import com.solesonic.model.chat.attachment.ChatAttachmentSummary;
import com.solesonic.model.image.GeneratedImageSummary;
import com.solesonic.model.pipeline.PipelineRunSummary;
import com.solesonic.model.video.GeneratedVideoSummary;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.ai.chat.messages.MessageType;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import com.solesonic.model.chat.ActivitySnapshot;
import com.solesonic.model.chat.ToolCallSummary;

@SuppressWarnings("unused")
@Entity
public class ChatMessage {
    @Id
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    private UUID chatId;

    /**
     * Who sent a {@code USER} message in a shared chat, which several participants share. Null
     * everywhere else: a conversation's messages are all its owner's.
     */
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private UUID senderUserId;

    private ZonedDateTime timestamp;

    @Enumerated(EnumType.STRING)
    private MessageType messageType;

    @Column(columnDefinition = "TEXT")
    private String message;

    @Column(columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    private Set<String> commands;

    private UUID elicitationId;

    @Column(columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    private Map<String, Object> elicitationResponse;

    @Column(columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    private Map<String, Object> progressData;

    /**
     * What the model server reported about this turn, including which model answered it — set only on
     * {@code ASSISTANT} messages, and only after the chat memory advisor has already written the row.
     * That ordering is forced: the token counts arrive on the final, generation-less chunk of the
     * stream, which is long after the advisor saves. Stays null for a turn no chat model answered, an
     * A2A delegation above all. Persisted, unlike {@link #generatedImages}, because there is no other
     * table to reconstruct it from.
     * <p>
     * This is the only place a message records its model. The former {@code model} column held the
     * user's configured preference at save time, which is what was asked for rather than what
     * actually ran; {@link ResponseMetadata#model()} is the server's own answer to the same question.
     */
    @Column(columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    private ResponseMetadata responseMetadata;

    /**
     * The per-model-call breakdown behind {@link #responseMetadata}'s summed totals — one entry per
     * round trip, so a tool-calling turn has several. This is where the per-call rate fields
     * ({@code predictedPerSecond}, {@code promptPerSecond}, and their per-token-millis counterparts)
     * and the LiteLLM proxy breakdown live, none of which are meaningful summed across round trips
     * and so never appear on {@link ResponseMetadata} itself.
     * <p>
     * {@code READ_ONLY} rather than unrestricted: it is a genuine server-reported value, and nothing
     * currently binds a {@link ChatMessage} from client-supplied JSON, but the same access
     * restriction {@link #id} already carries is cheap insurance against a future endpoint doing so
     * and letting a client fabricate its own accounting. It is a column of its own rather than a
     * component of {@link ResponseMetadata} for the same reason as always — that record is both the
     * persisted value and the returned one, and no annotation can hide a field from one without
     * hiding it from the other.
     */
    @Column(columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private List<ModelCallMetadata> responseMetadataCalls;

    /**
     * The tool calls this assistant message's turn made, in the order they finished, for the chat's
     * tool log. Read-only for the same reason as {@link #responseMetadataCalls}.
     */
    @Column(columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private List<ToolCallSummary> toolCalls;

    /**
     * The cards this assistant message's turn showed, such as the calendar. Read-only for the same reason as
     * {@link #responseMetadataCalls}.
     */
    @Column(columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private List<ActivitySnapshot> activities;

    /**
     * The trace of the request that produced this {@code ASSISTANT} message, so it can be opened in HyperDX.
     * Null on every other message, and on a reply whose request was not traced. Read-only for the same reason
     * as {@link #responseMetadataCalls}.
     */
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private String traceId;

    @Transient
    private List<ChatAttachmentSummary> attachments;

    /**
     * Images this turn generated, by reference only — never bytes. Transient for the same reason
     * {@link #attachments} is: the rows live in {@code generated_image}, and this is the view of
     * them that a client rendering the conversation needs.
     */
    @Transient
    private List<GeneratedImageSummary> generatedImages;

    /**
     * Videos this turn asked for, by reference only, in whatever state they are in: a pending video
     * is shown as such, and the client polls it. Transient like {@link #generatedImages}.
     */
    @Transient
    private List<GeneratedVideoSummary> generatedVideos;

    /**
     * Printable 3D models this turn asked for, by reference only, as solesonic-3d-generation gives them. Transient like
     * {@link #generatedVideos}.
     */
    @Transient
    private List<Map<String, Object>> generated3dModels;

    /**
     * Deploy runs this turn started or reported on, as last read. Transient like {@link #generatedVideos}.
     */
    @Transient
    private List<PipelineRunSummary> pipelineRuns;

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public UUID getSenderUserId() {
        return senderUserId;
    }

    public void setSenderUserId(UUID senderUserId) {
        this.senderUserId = senderUserId;
    }

    public ZonedDateTime getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(ZonedDateTime timestamp) {
        this.timestamp = timestamp;
    }

    public MessageType getMessageType() {
        return messageType;
    }

    public void setMessageType(MessageType messageType) {
        this.messageType = messageType;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String userMessage) {
        this.message = userMessage;
    }

    @SuppressWarnings("unused")
    public UUID getChatId() {
        return chatId;
    }

    public void setChatId(UUID chatId) {
        this.chatId = chatId;
    }

    public Set<String> getCommands() {
        return commands;
    }

    public void setCommands(Set<String> commands) {
        this.commands = commands;
    }

    public UUID getElicitationId() {
        return elicitationId;
    }

    public void setElicitationId(UUID elicitationId) {
        this.elicitationId = elicitationId;
    }

    public Map<String, Object> getElicitationResponse() {
        return elicitationResponse;
    }

    public void setElicitationResponse(Map<String, Object> elicitationResponse) {
        this.elicitationResponse = elicitationResponse;
    }

    public Map<String, Object> getProgressData() {
        return progressData;
    }

    public void setProgressData(Map<String, Object> progressData) {
        this.progressData = progressData;
    }

    public ResponseMetadata getResponseMetadata() {
        return responseMetadata;
    }

    public void setResponseMetadata(ResponseMetadata responseMetadata) {
        this.responseMetadata = responseMetadata;
    }

    public List<ActivitySnapshot> getActivities() {
        return activities;
    }

    public void setActivities(List<ActivitySnapshot> activities) {
        this.activities = activities;
    }

    public List<ToolCallSummary> getToolCalls() {
        return toolCalls;
    }

    public void setToolCalls(List<ToolCallSummary> toolCalls) {
        this.toolCalls = toolCalls;
    }

    public String getTraceId() {
        return traceId;
    }

    public void setTraceId(String traceId) {
        this.traceId = traceId;
    }

    public List<ModelCallMetadata> getResponseMetadataCalls() {
        return responseMetadataCalls;
    }

    public void setResponseMetadataCalls(List<ModelCallMetadata> responseMetadataCalls) {
        this.responseMetadataCalls = responseMetadataCalls;
    }

    public List<ChatAttachmentSummary> getAttachments() {
        return attachments;
    }

    public void setAttachments(List<ChatAttachmentSummary> attachments) {
        this.attachments = attachments;
    }

    public List<GeneratedImageSummary> getGeneratedImages() {
        return generatedImages;
    }

    public void setGeneratedImages(List<GeneratedImageSummary> generatedImages) {
        this.generatedImages = generatedImages;
    }

    public List<GeneratedVideoSummary> getGeneratedVideos() {
        return generatedVideos;
    }

    public void setGeneratedVideos(List<GeneratedVideoSummary> generatedVideos) {
        this.generatedVideos = generatedVideos;
    }

    public List<PipelineRunSummary> getPipelineRuns() {
        return pipelineRuns;
    }

    public void setPipelineRuns(List<PipelineRunSummary> pipelineRuns) {
        this.pipelineRuns = pipelineRuns;
    }

    public List<Map<String, Object>> getGenerated3dModels() {
        return generated3dModels;
    }

    public void setGenerated3dModels(List<Map<String, Object>> generated3dModels) {
        this.generated3dModels = generated3dModels;
    }
}
