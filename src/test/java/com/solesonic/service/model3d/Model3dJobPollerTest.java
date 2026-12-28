package com.solesonic.service.model3d;

import com.solesonic.exception.model3d.Model3dGenerationException;
import com.solesonic.model.model3d.Generated3dModel;
import com.solesonic.model.model3d.Model3dErrorCode;
import com.solesonic.model.model3d.Model3dFormat;
import com.solesonic.model.model3d.Model3dKind;
import com.solesonic.model.model3d.Model3dStatus;
import com.solesonic.model.push.PushEvent;
import com.solesonic.service.chat.events.NotificationService;
import com.solesonic.service.push.PushNotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.file.Path;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class Model3dJobPollerTest {

    @Mock
    private Generated3dModelService generated3dModelService;
    @Mock
    private Model3dServiceClient model3dServiceClient;
    @Mock
    private NotificationService notificationService;
    @Mock
    private PushNotificationService pushNotificationService;

    @TempDir
    private Path tempDir;

    private Model3dJobPoller model3dJobPoller;

    @BeforeEach
    void setUp() {
        model3dJobPoller = new Model3dJobPoller(generated3dModelService, model3dServiceClient, notificationService,
                pushNotificationService, Duration.ofHours(3));
    }

    @Test
    void recordsProgressOnlyWhenItChanged() {
        Generated3dModel model = model(Model3dKind.PART, ZonedDateTime.now());
        when(model3dServiceClient.retrieve(model.getProviderModelId())).thenReturn(answer("queued", 0, null), answer("in_progress", 40, null));

        model3dJobPoller.follow(model);
        verify(generated3dModelService, never()).recordProgress(any(), any(), anyInt());

        model3dJobPoller.follow(model);
        verify(generated3dModelService).recordProgress(model.getId(), Model3dStatus.IN_PROGRESS, 40);
    }

    @Test
    void downloadsEveryFileOfAPartTellsTheUserThenDropsTheServicesCopy() {
        Generated3dModel model = model(Model3dKind.PART, ZonedDateTime.now());
        when(generated3dModelService.filePath(eq(model.getId()), any())).thenAnswer(invocation ->
                tempDir.resolve("models").resolve(invocation.getArgument(1, Model3dFormat.class).value()));
        when(model3dServiceClient.retrieve(model.getProviderModelId())).thenReturn(answer("completed", 100, null));
        when(generated3dModelService.complete(model.getId(), List.of(60.0, 40.0, 5.0))).thenReturn(model);

        model3dJobPoller.follow(model);

        InOrder inOrder = inOrder(model3dServiceClient, generated3dModelService, pushNotificationService);
        for (Model3dFormat format : Model3dFormat.values()) {
            inOrder.verify(model3dServiceClient).downloadTo(model.getProviderModelId(), format, tempDir.resolve("models").resolve(format.value()));
        }
        inOrder.verify(generated3dModelService).complete(model.getId(), List.of(60.0, 40.0, 5.0));
        inOrder.verify(pushNotificationService).push(model.getUserId(), new PushEvent.Model3dReady(model.getChatId(), model.getId()));
        inOrder.verify(model3dServiceClient).delete(model.getProviderModelId());
        verify(notificationService).emitGenerated3dModel(eq(model.getChatId()), any());
        assertThat(tempDir.resolve("models")).isDirectory();
    }

    @Test
    void aDownloadThatFailsIsTriedAgainOnTheNextPass() {
        Generated3dModel model = model(Model3dKind.SCULPT, ZonedDateTime.now());
        when(generated3dModelService.pending()).thenReturn(List.of(model));
        when(generated3dModelService.filePath(any(), any())).thenReturn(tempDir.resolve("x"));
        when(model3dServiceClient.retrieve(model.getProviderModelId())).thenReturn(answer("completed", 100, null));
        doThrow(new Model3dGenerationException(Model3dErrorCode.BACKEND_UNAVAILABLE)).when(model3dServiceClient).downloadTo(any(), any(), any());

        model3dJobPoller.poll();

        verify(generated3dModelService, never()).complete(any(), any());
        verify(generated3dModelService, never()).fail(any(), any());
        verify(model3dServiceClient, never()).delete(any());
    }

    @Test
    void recordsAFailureWithItsCodeAndDoesNotPush() {
        Generated3dModel model = model(Model3dKind.SCULPT, ZonedDateTime.now());
        when(model3dServiceClient.retrieve(model.getProviderModelId())).thenReturn(answer("failed", 50, "not_printable"));
        when(generated3dModelService.fail(model.getId(), Model3dErrorCode.NOT_PRINTABLE, null)).thenReturn(model);

        model3dJobPoller.follow(model);

        verify(notificationService).emitGenerated3dModel(eq(model.getChatId()), any());
        verifyNoInteractions(pushNotificationService);
    }

    @Test
    void recordsWhatWasWrongWithAChange() {
        Generated3dModel model = model(Model3dKind.PART, ZonedDateTime.now());
        when(model3dServiceClient.retrieve(model.getProviderModelId())).thenReturn(answer("failed", 74, "edit_failed"));
        when(generated3dModelService.fail(model.getId(), Model3dErrorCode.EDIT_FAILED, "x")).thenReturn(model);

        model3dJobPoller.follow(model);

        verify(notificationService).emitGenerated3dModel(eq(model.getChatId()), any());
    }

    @Test
    void waitsForAnUnavailableServiceButGivesUpOnAJobItDoesNotKnow() {
        Generated3dModel model = model(Model3dKind.SCULPT, ZonedDateTime.now());
        when(model3dServiceClient.retrieve(model.getProviderModelId()))
                .thenThrow(new Model3dGenerationException(Model3dErrorCode.BACKEND_UNAVAILABLE))
                .thenThrow(new Model3dGenerationException(Model3dErrorCode.GENERATION_FAILED));
        when(generated3dModelService.fail(model.getId(), Model3dErrorCode.GENERATION_FAILED)).thenReturn(model);

        model3dJobPoller.follow(model);
        verify(generated3dModelService, never()).fail(any(), any());

        model3dJobPoller.follow(model);
        verify(generated3dModelService).fail(model.getId(), Model3dErrorCode.GENERATION_FAILED);
    }

    @Test
    void timesOutAModelPastItsDeadline() {
        Generated3dModel model = model(Model3dKind.SCULPT, ZonedDateTime.now().minusHours(4));
        when(generated3dModelService.fail(model.getId(), Model3dErrorCode.GENERATION_TIMEOUT)).thenReturn(model);

        model3dJobPoller.follow(model);

        verifyNoInteractions(model3dServiceClient);
    }

    @Test
    void theFailuresOfAChangeAreToldApart() {
        assertThat(Model3dJobPoller.errorCode("invalid_source")).isEqualTo(Model3dErrorCode.INVALID_SOURCE_MODEL);
        assertThat(Model3dJobPoller.errorCode("edit_failed")).isEqualTo(Model3dErrorCode.EDIT_FAILED);
    }

    private static Model3dServiceClient.ProviderModel answer(String status, int progress, String errorCode) {
        return new Model3dServiceClient.ProviderModel(UUID.randomUUID(), status, progress, null,
                "completed".equals(status) ? List.of(60.0, 40.0, 5.0) : null,
                errorCode == null ? null : new Model3dServiceClient.ProviderError(errorCode, "x"));
    }

    private static Generated3dModel model(Model3dKind kind, ZonedDateTime created) {
        Generated3dModel model = new Generated3dModel();
        model.setId(UUID.randomUUID());
        model.setUserId(UUID.randomUUID());
        model.setChatId(UUID.randomUUID());
        model.setProviderModelId(UUID.randomUUID());
        model.setKind(kind);
        model.setStatus(Model3dStatus.QUEUED);
        model.setCreated(created);
        return model;
    }
}
