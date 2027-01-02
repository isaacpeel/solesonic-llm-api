package com.solesonic.service.pipeline;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.solesonic.mcp.client.IdentityToolCallback;
import com.solesonic.model.pipeline.PipelineNext;
import com.solesonic.model.pipeline.PipelineRun;
import com.solesonic.model.pipeline.PipelineRunProgress;
import com.solesonic.model.pipeline.PipelineRunSummary;
import com.solesonic.service.chat.events.NotificationService;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static com.solesonic.mcp.client.IdentityToolCallback.USER_ID;
import static com.solesonic.mcp.client.IdentityToolCallback.USER_TOKEN;
import static com.solesonic.service.prompt.PromptService.CHAT_ID;

/**
 * Follows deploy runs for the progress card in chat. A run is read with the MCP server's {@code woodpecker_get_run} on the
 * user's own token, so the MCP server checks the deploy role each time. Nothing follows a run in the background: the card
 * asks while it is on screen, and a run nobody watched is read when its chat is next opened.
 */
@Service
public class PipelineRunProgressService {
    private static final Logger log = LoggerFactory.getLogger(PipelineRunProgressService.class);

    static final String GET_RUN = "woodpecker_get_run";

    private static final TypeReference<List<ToolText>> TOOL_TEXTS = new TypeReference<>() {
    };

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ToolText(String text) {
    }

    /** What a deploy tool's answer put on screen. */
    public enum Shown {
        NOTHING,
        CARD,
        /** The card of a deploy that this answer started: all there is to say about it. */
        STARTED
    }

    /** The parts that name runs in the answers of both deploy tools: a start names one, a status lists several. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record DeployAnswer(boolean started, long id, Long run, List<RunNumber> runs) {
        private List<Long> numbers() {
            return run != null ? List.of(run) : Stream.ofNullable(runs).flatMap(List::stream).map(RunNumber::run).toList();
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RunNumber(long run) {
    }

    private final PipelineRunService pipelineRunService;
    private final DeploymentChatService deploymentChatService;
    private final McpSyncClient mcpSyncClient;
    private final NotificationService notificationService;
    private final JsonMapper jsonMapper;

    public PipelineRunProgressService(PipelineRunService pipelineRunService, DeploymentChatService deploymentChatService, McpSyncClient mcpSyncClient,
                                      NotificationService notificationService, JsonMapper jsonMapper) {
        this.pipelineRunService = pipelineRunService;
        this.deploymentChatService = deploymentChatService;
        this.mcpSyncClient = mcpSyncClient;
        this.notificationService = notificationService;
        this.jsonMapper = jsonMapper;
    }

    /** Files the chat under "Deployments". Never throws: the deploy matters more. */
    public void fileChat(Map<String, Object> toolContext) {
        if (!(toolContext.get(CHAT_ID) instanceof UUID chatId)) {
            return;
        }

        try {
            deploymentChatService.file(chatId);
        } catch (RuntimeException failure) {
            log.warn("Could not file chat {} under the deployments", chatId, failure);
        }
    }

    /**
     * Shows a card in the chat for every run that a deploy tool's answer names. Never throws: the answer itself matters more.
     * The card of a run that was only checked comes with the end of the reply, because a deploy started later in the same
     * reply drops it. A card that an earlier message already has is updated at once.
     */
    public Shown show(String toolAnswer, Map<String, Object> toolContext) {
        if (!(toolContext.get(USER_ID) instanceof UUID userId) || !(toolContext.get(CHAT_ID) instanceof UUID chatId)
                || !(toolContext.get(USER_TOKEN) instanceof String userToken)) {
            return Shown.NOTHING;
        }

        Shown shown = Shown.NOTHING;

        try {
            for (ToolText toolText : jsonMapper.readValue(toolAnswer, TOOL_TEXTS)) {
                DeployAnswer answer = jsonMapper.readValue(toolText.text(), DeployAnswer.class);

                for (long number : answer.numbers()) {
                    Optional<PipelineRunProgress> latest = read(answer.id(), number, userToken)
                            .map(read -> withNextCard(userId, chatId, null, read, userToken));

                    if (latest.isPresent()) {
                        if (answer.started()) {
                            pipelineRunService.dropChecked(chatId);
                        }

                        PipelineRunSummary card = pipelineRunService.record(userId, chatId, null, latest.get());

                        if (answer.started() || card.chatMessageId() != null) {
                            notificationService.emitPipelineRun(chatId, card);
                        }

                        shown = answer.started() ? Shown.STARTED : Shown.CARD;
                    }
                }
            }
        } catch (RuntimeException failure) {
            log.warn("Could not show the progress of a deploy in chat {}", chatId, failure);
        }

        return shown;
    }

    /**
     * The status the card polls: read anew until the run has ended and the deploy after it is started, and as last read when
     * that fails, as it does while the MCP server is itself being deployed.
     */
    public PipelineRunSummary latest(UUID pipelineRunId, UUID userId, String userToken) {
        PipelineRun pipelineRun = pipelineRunService.get(pipelineRunId, userId);

        if (!pipelineRun.isFollowed()) {
            return pipelineRun.summary();
        }

        return read(pipelineRun.getRepositoryId(), pipelineRun.getRunNumber(), userToken)
                .map(latest -> withNextCard(userId, pipelineRun.getChatId(), pipelineRun.getChatMessageId(), latest, userToken))
                .map(latest -> pipelineRunService.update(pipelineRunId, userId, latest))
                .orElseGet(pipelineRun::summary);
    }

    /**
     * Gives the deploy that was started after this run its own card, on the same message. While that can't be read, the run
     * says that it is still waiting, so that the card asks again.
     */
    private PipelineRunProgress withNextCard(UUID userId, UUID chatId, UUID chatMessageId, PipelineRunProgress latest, String userToken) {
        PipelineNext next = latest.next();

        if (next == null || next.run() == null) {
            return latest;
        }

        UUID card = read(next.id(), next.run(), userToken)
                .map(started -> withNextCard(userId, chatId, chatMessageId, started, userToken))
                .map(started -> pipelineRunService.record(userId, chatId, chatMessageId, started).pipelineRunId())
                .orElse(null);

        return latest.withNext(new PipelineNext(next.id(), next.name(), card == null ? null : next.run(), null, card));
    }

    private Optional<PipelineRunProgress> read(long repositoryId, long number, String userToken) {
        CallToolRequest request = CallToolRequest.builder(GET_RUN)
                .arguments(Map.of("id", repositoryId, "run", number))
                .build();

        try {
            CallToolResult result = IdentityToolCallback.withUserToken(userToken, () -> mcpSyncClient.callTool(request));

            if (Boolean.TRUE.equals(result.isError()) || !(result.content().getFirst() instanceof TextContent content)) {
                log.warn("The MCP server could not read run {} of pipeline {}", number, repositoryId);
                return Optional.empty();
            }

            return Optional.of(jsonMapper.readValue(content.text(), PipelineRunProgress.class));
        } catch (RuntimeException failure) {
            log.warn("Could not read run {} of pipeline {}: {}", number, repositoryId, failure.toString());
            return Optional.empty();
        }
    }
}
