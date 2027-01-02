package com.solesonic.service.pipeline;

import com.solesonic.mcp.client.IdentityToolCallback;
import com.solesonic.model.pipeline.PipelineAgentState;
import com.solesonic.model.pipeline.PipelineNext;
import com.solesonic.model.pipeline.PipelineRun;
import com.solesonic.model.pipeline.PipelineRunProgress;
import com.solesonic.model.pipeline.PipelineRunSummary;
import com.solesonic.model.pipeline.PipelineStage;
import com.solesonic.repository.pipeline.PipelineRunRepository;
import com.solesonic.service.chat.events.NotificationService;
import com.solesonic.service.pipeline.PipelineRunProgressService.Shown;
import com.solesonic.tools.PipelineRunToolCallback;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PipelineRunProgressServiceTest {

    private static final UUID USER = UUID.randomUUID();
    private static final UUID CHAT = UUID.randomUUID();
    private static final UUID CARD = UUID.randomUUID();
    private static final UUID NEXT_CARD = UUID.randomUUID();
    private static final UUID MESSAGE = UUID.randomUUID();
    private static final Map<String, Object> CONTEXT = Map.of("userId", USER, "chatId", CHAT, "userToken", "user-token");

    private final PipelineRunRepository repository = mock(PipelineRunRepository.class);
    private final DeploymentChatService deploymentChatService = mock(DeploymentChatService.class);
    private final McpSyncClient mcpSyncClient = mock(McpSyncClient.class);
    private final NotificationService notificationService = mock(NotificationService.class);
    private final PipelineRunProgressService service = new PipelineRunProgressService(new PipelineRunService(repository),
            deploymentChatService, mcpSyncClient, notificationService, JsonMapper.builder().build());

    @BeforeEach
    void saveReturnsTheRow() {
        when(repository.save(any())).thenAnswer(call -> call.getArgument(0));
        when(repository.findByChatIdAndRepositoryIdAndRunNumber(any(), anyLong(), anyLong())).thenReturn(Optional.empty());
    }

    private void mcpAnswers(String state, int progress, boolean error) {
        when(mcpSyncClient.callTool(any(CallToolRequest.class))).thenAnswer(call -> {
            assertThat(IdentityToolCallback.hasContext()).as("called as the user").isTrue();
            CallToolRequest request = call.getArgument(0);
            assertThat(request.name()).isEqualTo("woodpecker_get_run");
            return CallToolResult.builder().isError(error).content(List.of(TextContent.builder("""
                    {"id":1,"name":"solesonic-agents","run":%s,"state":"%s","progress":%d,"activity":"Testing",
                     "createdAt":"2026-12-30T07:00:00-05:00","branch":"main","commit":"abc","url":"https://ci.test/1",
                     "agents":[{"name":"nba-agent","state":"running"}],
                     "stages":[{"name":"test","state":"running","done":0,"total":1,"startedAt":"2026-12-30T07:01:00-05:00"}],"added":"later"}"""
                    .formatted(request.arguments().get("run"), state, progress)).build())).build();
        });
    }

    private static String answer(String json) {
        return "[{\"type\":\"text\",\"text\":\"" + json.replace("\"", "\\\"") + "\"}]";
    }

    private static PipelineRun stored(String state) {
        return new PipelineRun(USER, CHAT, null, new PipelineRunProgress(1, "solesonic-agents", 80, state, 20, "Building",
                ZonedDateTime.now(), null, "main", "abc", "url", List.of(), null, null));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"started\":true,\"id\":1,\"name\":\"solesonic-agents\",\"run\":80,\"state\":\"pending\"}",
            "{\"started\":false,\"id\":1,\"run\":80,\"message\":\"already running\"}",
            "{\"id\":1,\"name\":\"solesonic-agents\",\"runs\":[{\"run\":80,\"state\":\"running\"}]}"})
    void aRunNamedByEitherDeployToolGetsACard(String json) {
        mcpAnswers("running", 40, false);

        assertThat(service.show(answer(json), CONTEXT)).isEqualTo(json.contains("\"started\":true") ? Shown.STARTED : Shown.CARD);

        ArgumentCaptor<PipelineRun> stored = ArgumentCaptor.captor();
        verify(repository).save(stored.capture());
        PipelineRunSummary card = stored.getValue().summary();
        assertThat(card.run()).isEqualTo(80);
        assertThat(card.progress()).isEqualTo(40);
        assertThat(card.agents()).containsExactly(new PipelineAgentState("nba-agent", "running"));
        assertThat(card.stages()).containsExactly(new PipelineStage("test", "running", 0, 1, "2026-12-30T07:01:00-05:00", null));
        assertThat(IdentityToolCallback.hasContext()).isFalse();
    }

    @Test
    void aStartedRunIsSentAtOnce_aCheckedOneWaitsForTheEndOfTheReply() {
        mcpAnswers("running", 40, false);

        service.show(answer("{\"id\":1,\"runs\":[{\"run\":79}]}"), CONTEXT);
        verifyNoInteractions(notificationService);

        service.show(answer("{\"started\":true,\"id\":1,\"run\":80}"), CONTEXT);
        verify(notificationService).emitPipelineRun(eq(CHAT), argThat(card -> card.run() == 80));
    }

    @Test
    void aCheckedRunThatAnEarlierMessageShowsIsUpdatedAtOnce() {
        PipelineRun bound = stored("running");
        ReflectionTestUtils.setField(bound, "chatMessageId", UUID.randomUUID());
        when(repository.findByChatIdAndRepositoryIdAndRunNumber(CHAT, 1, 80)).thenReturn(Optional.of(bound));
        mcpAnswers("success", 100, false);

        service.show(answer("{\"id\":1,\"runs\":[{\"run\":80}]}"), CONTEXT);

        verify(notificationService).emitPipelineRun(eq(CHAT), argThat(card -> "success".equals(card.state())));
    }

    @Test
    void startingADeployDropsTheEndedRunsCheckedInTheSameReply() {
        PipelineRun ended = stored("success");
        when(repository.findByChatIdAndChatMessageIdIsNull(CHAT)).thenReturn(List.of(ended, stored("running")));
        mcpAnswers("running", 40, false);

        service.show(answer("{\"id\":1,\"runs\":[{\"run\":80}]}"), CONTEXT);
        verify(repository, never()).deleteAll(any());

        service.show(answer("{\"started\":true,\"id\":1,\"run\":81}"), CONTEXT);
        verify(repository).deleteAll(List.of(ended));
    }

    @Test
    void aStatusWithSeveralRunsShowsEach() {
        mcpAnswers("success", 100, false);

        service.show(answer("{\"id\":1,\"runs\":[{\"run\":80},{\"run\":79}]}"), CONTEXT);

        verify(repository, times(2)).save(any());
    }

    @Test
    void aRunTheChatAlreadyShowsKeepsItsRow() {
        PipelineRun existing = stored("running");
        when(repository.findByChatIdAndRepositoryIdAndRunNumber(CHAT, 1, 80)).thenReturn(Optional.of(existing));
        mcpAnswers("success", 100, false);

        service.show(answer("{\"id\":1,\"run\":80}"), CONTEXT);

        verify(repository).save(existing);
        assertThat(existing.isActive()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"started\":false,\"id\":1,\"message\":\"Not approved\"}", "{\"id\":1,\"runs\":[]}", "not json"})
    void anAnswerWithoutARunShowsNothingAndNeverFails(String json) {
        assertThat(service.show(answer(json), CONTEXT)).isEqualTo(Shown.NOTHING);
        verifyNoInteractions(mcpSyncClient, notificationService);
    }

    @Test
    void withoutAUserOrChatNothingIsShown() {
        assertThat(service.show(answer("{\"id\":1,\"run\":80}"), Map.of("chatId", CHAT))).isEqualTo(Shown.NOTHING);
        verifyNoInteractions(mcpSyncClient);
    }

    @Test
    void anActiveRunIsReadAnew_andStored() {
        when(repository.findByIdAndUserId(CARD, USER)).thenReturn(Optional.of(stored("running")));
        mcpAnswers("success", 100, false);

        PipelineRunSummary latest = service.latest(CARD, USER, "user-token");

        assertThat(latest.state()).isEqualTo("success");
        verify(repository).save(any());
    }

    @Test
    void theRowIsReadAgainBeforeItIsStored_soABindingMadeMeanwhileStays() {
        PipelineRun before = stored("running");
        PipelineRun bound = stored("running");
        when(repository.findByIdAndUserId(CARD, USER)).thenReturn(Optional.of(before), Optional.of(bound));
        mcpAnswers("running", 60, false);

        service.latest(CARD, USER, "user-token");

        verify(repository).save(bound);
    }

    /** Run 80 has succeeded and is followed by run 35 of pipeline 5. {@code next} is what the MCP server says of that. */
    private PipelineRun followedRun(String next, boolean nextReadable) {
        PipelineRun first = stored("running");
        ReflectionTestUtils.setField(first, "chatMessageId", MESSAGE);
        when(repository.findByIdAndUserId(CARD, USER)).thenReturn(Optional.of(first));
        when(repository.save(any())).thenAnswer(call -> {
            PipelineRun saved = call.getArgument(0);
            if (saved != null && saved != first) {
                ReflectionTestUtils.setField(saved, "id", NEXT_CARD);
            }
            return saved;
        });
        when(mcpSyncClient.callTool(any(CallToolRequest.class))).thenAnswer(call -> {
            CallToolRequest request = call.getArgument(0);
            boolean isFirst = request != null && Long.valueOf(80).equals(request.arguments().get("run"));
            String json = isFirst
                    ? "{\"id\":1,\"name\":\"solesonic-agents\",\"run\":80,\"state\":\"success\",\"progress\":100,\"next\":" + next + "}"
                    : "{\"id\":5,\"name\":\"solesonic-llm-ui\",\"run\":35,\"state\":\"running\",\"progress\":10}";
            return CallToolResult.builder().isError(!isFirst && !nextReadable)
                    .content(List.of(TextContent.builder(json).build())).build();
        });
        return first;
    }

    @Test
    void anEndedRunIsReadUntilTheDeployAfterItIsStarted_whichGetsItsOwnCardOnTheSameMessage() {
        PipelineRun first = followedRun("{\"id\":5,\"name\":\"solesonic-llm-ui\"}", true);

        assertThat(service.latest(CARD, USER, "user-token").next().isWaiting()).isTrue();
        assertThat(first.isActive()).isFalse();
        assertThat(first.isFollowed()).isTrue();

        followedRun("{\"id\":5,\"name\":\"solesonic-llm-ui\",\"run\":35}", true);
        PipelineRunSummary latest = service.latest(CARD, USER, "user-token");

        assertThat(latest.next()).isEqualTo(new PipelineNext(5, "solesonic-llm-ui", 35L, null, NEXT_CARD));
        verify(repository).save(argThat(saved -> saved.getRunNumber() == 35 && MESSAGE.equals(saved.getChatMessageId())));
    }

    @Test
    void whileTheStartedDeployCantBeReadTheCardKeepsAsking() {
        PipelineRun first = followedRun("{\"id\":5,\"name\":\"solesonic-llm-ui\",\"run\":35}", false);

        assertThat(service.latest(CARD, USER, "user-token").next().isWaiting()).isTrue();
        assertThat(first.isFollowed()).isTrue();
    }

    @Test
    void aDeployThatWasGivenUpSaysWhy_andEndsTheReading() {
        PipelineRun first = followedRun("{\"id\":5,\"name\":\"solesonic-llm-ui\",\"message\":\"It wasn't started.\"}", true);

        assertThat(service.latest(CARD, USER, "user-token").next().message()).isEqualTo("It wasn't started.");
        assertThat(first.isFollowed()).isFalse();
    }

    @Test
    void anEndedRunIsNotReadAgain() {
        when(repository.findByIdAndUserId(CARD, USER)).thenReturn(Optional.of(stored("failure")));

        assertThat(service.latest(CARD, USER, "user-token").state()).isEqualTo("failure");
        verifyNoInteractions(mcpSyncClient);
    }

    @Test
    void whenTheMcpServerIsAwayOrRefuses_theLastReadStateStays() {
        when(repository.findByIdAndUserId(CARD, USER)).thenReturn(Optional.of(stored("running")));
        when(mcpSyncClient.callTool(any(CallToolRequest.class))).thenThrow(new IllegalStateException("restarting"));
        assertThat(service.latest(CARD, USER, "user-token").progress()).isEqualTo(20);

        org.mockito.Mockito.reset(mcpSyncClient);
        mcpAnswers("success", 100, true);
        assertThat(service.latest(CARD, USER, "user-token").state()).isEqualTo("running");
        verify(repository, never()).save(any());
    }

    @Test
    void anotherUsersRunIsNotFound() {
        assertThatThrownBy(() -> service.latest(CARD, UUID.randomUUID(), "user-token"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
    }

    @Test
    void aDeployThatFailsStillFilesItsChat() {
        ToolCallback tool = mock(ToolCallback.class);
        ToolContext context = new ToolContext(CONTEXT);
        when(tool.call("{}", context)).thenThrow(new IllegalStateException("no such pipeline"));

        assertThatThrownBy(() -> new PipelineRunToolCallback(tool, service).call("{}", context)).hasMessage("no such pipeline");

        verify(deploymentChatService).file(CHAT);
    }

    @Test
    void aChatThatCannotBeFiledIsStillDeployed() {
        doThrow(new IllegalStateException("database")).when(deploymentChatService).file(CHAT);
        ToolCallback tool = mock(ToolCallback.class);
        ToolContext context = new ToolContext(CONTEXT);
        when(tool.call("{}", context)).thenReturn("[]");

        assertThat(new PipelineRunToolCallback(tool, service).call("{}", context)).isEqualTo("[]");
    }

    @Test
    void theModelIsToldAboutTheCardOnlyWhenThereIsOne() {
        PipelineRunProgressService progress = mock(PipelineRunProgressService.class);
        ToolCallback tool = mock(ToolCallback.class);
        ToolContext context = new ToolContext(CONTEXT);
        when(tool.call("{}", context)).thenReturn("answer");
        PipelineRunToolCallback callback = new PipelineRunToolCallback(tool, progress);
        when(progress.show("answer", CONTEXT)).thenReturn(Shown.NOTHING);

        assertThat(callback.call("{}", context)).isEqualTo("answer");

        when(progress.show("answer", CONTEXT)).thenReturn(Shown.CARD);
        assertThat(callback.call("{}", context)).startsWith("answer").contains("live progress");
    }
}
