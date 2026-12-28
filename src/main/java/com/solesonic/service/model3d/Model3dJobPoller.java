package com.solesonic.service.model3d;

import com.solesonic.exception.model3d.Model3dGenerationException;
import com.solesonic.model.model3d.Generated3dModel;
import com.solesonic.model.model3d.Model3dErrorCode;
import com.solesonic.model.model3d.Model3dFormat;
import com.solesonic.model.push.PushEvent;
import com.solesonic.service.chat.events.NotificationService;
import com.solesonic.service.push.PushNotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZonedDateTime;

/**
 * Follows every 3D model still being made until it ends, and downloads a finished one's files once to local disk.
 * <p>
 * Driven by the database, not by memory, so a restart loses nothing. A lookup that fails is tried again on the next pass, until
 * the job's deadline. When a model ends, the chat is told on its side channel; when it succeeds, the owner gets a push if they
 * are not looking.
 */
@Component
public class Model3dJobPoller {
    private static final Logger log = LoggerFactory.getLogger(Model3dJobPoller.class);

    private final Generated3dModelService generated3dModelService;
    private final Model3dServiceClient model3dServiceClient;
    private final NotificationService notificationService;
    private final PushNotificationService pushNotificationService;
    private final Duration timeout;

    public Model3dJobPoller(Generated3dModelService generated3dModelService,
                            Model3dServiceClient model3dServiceClient,
                            NotificationService notificationService,
                            PushNotificationService pushNotificationService,
                            @Value("${solesonic.llm.model3d.timeout}") Duration timeout) {
        this.generated3dModelService = generated3dModelService;
        this.model3dServiceClient = model3dServiceClient;
        this.notificationService = notificationService;
        this.pushNotificationService = pushNotificationService;
        this.timeout = timeout;
    }

    @Scheduled(fixedDelayString = "${solesonic.llm.model3d.poll-interval}")
    public void poll() {
        for (Generated3dModel generated3dModel : generated3dModelService.pending()) {
            try {
                follow(generated3dModel);
            } catch (RuntimeException runtimeException) {
                log.error("Could not follow 3D model {}; trying again on the next pass", generated3dModel.getId(), runtimeException);
            }
        }
    }

    void follow(Generated3dModel generated3dModel) {
        if (ZonedDateTime.now().isAfter(generated3dModel.getCreated().plus(timeout))) {
            log.warn("3D model {} has not finished by its deadline; marking it timed out", generated3dModel.getId());
            ended(generated3dModelService.fail(generated3dModel.getId(), Model3dErrorCode.GENERATION_TIMEOUT));
            return;
        }

        Model3dServiceClient.ProviderModel providerModel;

        try {
            providerModel = model3dServiceClient.retrieve(generated3dModel.getProviderModelId());
        } catch (Model3dGenerationException model3dGenerationException) {
            //The service answered that it has no such job, so waiting won't help.
            if (model3dGenerationException.getErrorCode() == Model3dErrorCode.GENERATION_FAILED) {
                ended(generated3dModelService.fail(generated3dModel.getId(), Model3dErrorCode.GENERATION_FAILED));
                return;
            }

            log.warn("Status of 3D model {} is unavailable; trying again on the next pass", generated3dModel.getId());
            return;
        }

        switch (providerModel.modelStatus()) {
            case COMPLETED -> completed(generated3dModel, providerModel);
            case FAILED -> {
                String providerErrorCode = providerModel.error() == null ? null : providerModel.error().code();

                log.warn("3D model {} failed in the 3D service: {}", generated3dModel.getId(), providerErrorCode);
                Model3dErrorCode errorCode = errorCode(providerErrorCode);
                //Only a change's message says more than the code does.
                String errorDetail = errorCode == Model3dErrorCode.EDIT_FAILED ? providerModel.error().message() : null;

                ended(generated3dModelService.fail(generated3dModel.getId(), errorCode, errorDetail));
            }
            default -> {
                if (providerModel.modelStatus() != generated3dModel.getStatus() || providerModel.progress() != generated3dModel.getProgress()) {
                    generated3dModelService.recordProgress(generated3dModel.getId(), providerModel.modelStatus(), providerModel.progress());
                }
            }
        }
    }

    private void completed(Generated3dModel generated3dModel, Model3dServiceClient.ProviderModel providerModel) {
        for (Model3dFormat format : generated3dModel.getKind().formats()) {
            Path file = generated3dModelService.filePath(generated3dModel.getId(), format);

            try {
                Files.createDirectories(file.getParent());
            } catch (IOException ioException) {
                throw new UncheckedIOException("Could not create " + file.getParent(), ioException);
            }

            model3dServiceClient.downloadTo(generated3dModel.getProviderModelId(), format, file);
        }

        Generated3dModel completed = generated3dModelService.complete(generated3dModel.getId(), providerModel.dimensionsMm());

        log.info("3D model {} completed", completed.getId());

        ended(completed);

        if (completed.getChatId() != null) {
            pushNotificationService.push(completed.getUserId(), new PushEvent.Model3dReady(completed.getChatId(), completed.getId()));
        }

        try {
            model3dServiceClient.delete(generated3dModel.getProviderModelId());
        } catch (Model3dGenerationException _) {
            log.warn("The 3D service still holds its copy of 3D model {}", completed.getId());
        }
    }

    private void ended(Generated3dModel generated3dModel) {
        if (generated3dModel.getChatId() != null) {
            notificationService.emitGenerated3dModel(generated3dModel.getChatId(), generated3dModelService.summary(generated3dModel));
        }
    }

    /**
     * The 3D service's failure codes, mapped onto the ones the user is told about.
     */
    static Model3dErrorCode errorCode(String providerErrorCode) {
        return switch (providerErrorCode == null ? "" : providerErrorCode) {
            case "generation_timeout" -> Model3dErrorCode.GENERATION_TIMEOUT;
            case "backend_unavailable" -> Model3dErrorCode.BACKEND_UNAVAILABLE;
            case "not_printable" -> Model3dErrorCode.NOT_PRINTABLE;
            case "invalid_source" -> Model3dErrorCode.INVALID_SOURCE_MODEL;
            case "edit_failed" -> Model3dErrorCode.EDIT_FAILED;
            case "design_failed" -> Model3dErrorCode.DESIGN_FAILED;
            default -> Model3dErrorCode.GENERATION_FAILED;
        };
    }
}
