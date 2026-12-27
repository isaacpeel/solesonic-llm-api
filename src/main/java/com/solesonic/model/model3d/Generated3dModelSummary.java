package com.solesonic.model.model3d;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

/**
 * A 3D model and its state: the chat turn's reference, the side-channel {@code model3d} event, and the status the client
 * polls. The files are fetched from {@code contentUrl} with {@code ?format=} once {@code status} is {@code completed}.
 *
 * @param contentUrl      context-relative path of the files; usable once completed
 * @param formats         the files it comes as, STL first
 * @param progress        0 to 100
 * @param progressMessage what is being done now; only on the status the client polls, while the model is pending
 * @param errorCode       why it failed; null unless failed
 * @param errorMessage    user-safe text for {@code errorCode}
 * @param dimensionsMm    measured width, depth and height; null until completed
 */
public record Generated3dModelSummary(UUID modelId,
                                      UUID chatId,
                                      UUID chatMessageId,
                                      Model3dKind kind,
                                      String prompt,
                                      String contentUrl,
                                      List<Model3dFormat> formats,
                                      Model3dStatus status,
                                      int progress,
                                      String progressMessage,
                                      Model3dErrorCode errorCode,
                                      String errorMessage,
                                      List<Double> dimensionsMm,
                                      ZonedDateTime created,
                                      ZonedDateTime completed) {

    public Generated3dModelSummary withLiveProgress(int liveProgress, String liveProgressMessage) {
        return new Generated3dModelSummary(modelId, chatId, chatMessageId, kind, prompt, contentUrl, formats, status,
                liveProgress, liveProgressMessage, errorCode, errorMessage, dimensionsMm, created, completed);
    }
}
