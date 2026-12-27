package com.solesonic.service.image;

import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import com.solesonic.model.image.MediaOrientation;
import com.solesonic.exception.image.ImageGenerationException;
import com.solesonic.exception.llm.LlmKeyMissingException;
import com.solesonic.model.chat.attachment.ChatAttachment;
import com.solesonic.model.image.GeneratedImageBytes;
import com.solesonic.model.image.GeneratedImageSummary;
import com.solesonic.model.image.ImageGenerationProgress;
import com.solesonic.model.image.ImageGenerationFailure;
import com.solesonic.model.image.ImageGenerationMetadata;
import com.solesonic.model.image.PreviousImage;
import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.service.chat.attachment.ChatAttachmentService;
import com.solesonic.service.llm.UserLlmKeyService;
import com.solesonic.service.user.UserProfileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static com.solesonic.model.image.MediaOrientation.LANDSCAPE;
import static com.solesonic.model.image.ImageGenerationErrorCode.GENERATION_TIMEOUT;
import static com.solesonic.model.image.ImageGenerationErrorCode.INVALID_PROMPT;
import static com.solesonic.model.image.ImageGenerationErrorCode.INVALID_REFERENCE_IMAGE;
import static com.solesonic.model.image.ImageGenerationErrorCode.RATE_LIMITED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ImageGenerationServiceTest {

    private static final byte[] PNG_BYTES = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    private static final LlmApiKey LLM_API_KEY = new LlmApiKey("sk-user-0000000001");
    private static final int MAX_REFERENCE_IMAGES = 16;

    @Mock
    private LiteLlmImageClient liteLlmImageClient;

    @Mock
    private GeneratedImageService generatedImageService;

    @Mock
    private ChatAttachmentService chatAttachmentService;

    @Mock
    private UserLlmKeyService userLlmKeyService;

    @Mock
    private UserProfileService userProfileService;

    @Mock
    private ImageProgressClient imageProgressClient;

    private ImageGenerationService imageGenerationService;
    private UUID userId;

    @BeforeEach
    void setUp() {
        imageGenerationService = service(1, Duration.ofSeconds(1), Duration.ofMinutes(10));

        userId = UUID.randomUUID();

        when(userLlmKeyService.requireKey(userId)).thenReturn(LLM_API_KEY);
        when(liteLlmImageClient.generate(anyString(), anyString(), any(), any())).thenReturn(bytes("solesonic-image (izzy-bot)"));
        when(liteLlmImageClient.edit(anyString(), anyList(), any(), any(), any())).thenReturn(bytes("solesonic-image-edit (izzy-bot)"));
        when(generatedImageService.store(any(), any(), any(), any(), any(), any(), any())).thenReturn(summary());
    }

    @Test
    void generate_withoutReferencesCallsGenerationsOnTheUsersKey() {
        imageGenerationService.generate("  a lighthouse  ", List.of(), userId);

        verify(liteLlmImageClient).generate("a lighthouse", "1344x768", LLM_API_KEY, userId.toString());
        verify(liteLlmImageClient, never()).edit(anyString(), anyList(), any(), any(), any());
        verify(generatedImageService).store(eq(userId), isNull(), eq("a lighthouse"), eq(PNG_BYTES), eq("image/png"),
                any(), eq(List.of()));
    }

    @Test
    void generate_namesTheUserByUsernameForTheImageArchive() {
        when(userProfileService.username(userId)).thenReturn(Optional.of("jdoe"));

        imageGenerationService.generate("a lighthouse", List.of(), userId);

        verify(liteLlmImageClient).generate("a lighthouse", "1344x768", LLM_API_KEY, "jdoe");
    }

    @Test
    void generate_namesTheUserByIdWhenThereIsNoUsername() {
        when(userProfileService.username(userId)).thenReturn(Optional.of(" "));

        imageGenerationService.generate("a lighthouse", List.of(), userId);

        verify(liteLlmImageClient).generate("a lighthouse", "1344x768", LLM_API_KEY, userId.toString());
    }

    @Test
    void generate_withReferencesCallsEditsWithTheAttachmentsInOrder() {
        ChatAttachment first = attachment();
        ChatAttachment second = attachment();
        when(chatAttachmentService.attachments(eq(userId), anySet())).thenReturn(List.of(second, first));

        imageGenerationService.generate("put us on a beach", List.of(first.getId(), second.getId()), userId);

        verify(liteLlmImageClient).edit("put us on a beach", List.of(first, second), null, LLM_API_KEY, userId.toString());
        verify(generatedImageService).store(eq(userId), isNull(), eq("put us on a beach"), any(), any(), any(),
                eq(List.of(first.getId(), second.getId())));
    }

    @Test
    void generate_storesTheModelSizeAndMeasuredTimeAndNothingTheServiceDoesNotReturn() {
        imageGenerationService.generate("a lighthouse", List.of(), userId);

        ArgumentCaptor<ImageGenerationMetadata> metadataCaptor = ArgumentCaptor.forClass(ImageGenerationMetadata.class);
        verify(generatedImageService).store(any(), any(), any(), any(), any(), metadataCaptor.capture(), any());

        ImageGenerationMetadata imageGenerationMetadata = metadataCaptor.getValue();

        assertThat(imageGenerationMetadata.model()).isEqualTo("solesonic-image (izzy-bot)");
        assertThat(imageGenerationMetadata.width()).isEqualTo(1024);
        assertThat(imageGenerationMetadata.height()).isEqualTo(768);
        assertThat(imageGenerationMetadata.seed()).isNull();
        assertThat(imageGenerationMetadata.steps()).isNull();
        assertThat(imageGenerationMetadata.elapsedSeconds()).isNotNull().isGreaterThanOrEqualTo(0.0);
    }

    @Test
    void generate_aBlankPromptIsRefusedBeforeAnyCall() {
        assertThatThrownBy(() -> imageGenerationService.generate("   ", List.of(), userId))
                .isInstanceOfSatisfying(ImageGenerationException.class, imageGenerationException ->
                        assertThat(imageGenerationException.getErrorCode()).isEqualTo(INVALID_PROMPT));

        verifyNoInteractions(liteLlmImageClient);
    }

    /**
     * The same refusal chat gives a keyless user, ahead of admission so it never holds a GPU slot.
     */
    @Test
    void generate_forAUserWithNoKeyIsRefusedBeforeAdmission() {
        when(userLlmKeyService.requireKey(userId)).thenThrow(new LlmKeyMissingException());

        assertThatThrownBy(() -> imageGenerationService.generate("p", List.of(), userId))
                .isInstanceOf(LlmKeyMissingException.class);

        verifyNoInteractions(liteLlmImageClient);
    }

    @Test
    void generate_withAReferenceTheCallerCannotUseIsRefusedBeforeTheCall() {
        when(chatAttachmentService.attachments(eq(userId), anySet())).thenReturn(List.of());

        assertThatThrownBy(() -> imageGenerationService.generate("p", List.of(UUID.randomUUID()), userId))
                .isInstanceOfSatisfying(ImageGenerationException.class, imageGenerationException ->
                        assertThat(imageGenerationException.getErrorCode()).isEqualTo(INVALID_REFERENCE_IMAGE));

        verifyNoInteractions(liteLlmImageClient);
    }

    @Test
    void generate_withMoreReferencesThanTheServiceTakesIsRefusedBeforeTheCall() {
        List<UUID> tooMany = IntStream.rangeClosed(0, MAX_REFERENCE_IMAGES).mapToObj(_ -> UUID.randomUUID()).toList();

        assertThatThrownBy(() -> imageGenerationService.generate("p", tooMany, userId))
                .isInstanceOfSatisfying(ImageGenerationException.class, imageGenerationException -> {
                    assertThat(imageGenerationException.getErrorCode()).isEqualTo(INVALID_REFERENCE_IMAGE);
                    assertThat(imageGenerationException.getMessage()).contains("At most 16");
                });

        verifyNoInteractions(liteLlmImageClient, chatAttachmentService);
    }

    @Test
    void generate_withSixteenReferencesIsAccepted() {
        List<ChatAttachment> sixteen = IntStream.range(0, MAX_REFERENCE_IMAGES).mapToObj(_ -> attachment()).toList();
        when(chatAttachmentService.attachments(eq(userId), anySet())).thenReturn(sixteen);

        imageGenerationService.generate("p", sixteen.stream().map(ChatAttachment::getId).toList(), userId);

        verify(liteLlmImageClient).edit("p", sixteen, null, LLM_API_KEY, userId.toString());
    }

    @Test
    void generate_pastTheAdmissionBoundIsToldToRetry() throws InterruptedException {
        ImageGenerationService oneAtATime = service(1, Duration.ofMillis(50), Duration.ofMinutes(10));
        CountDownLatch inFlight = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        when(liteLlmImageClient.generate(eq("first"), anyString(), any(), any())).thenAnswer(_ -> {
            inFlight.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();

            return bytes("m");
        });

        Thread first = Thread.ofVirtual().start(() -> oneAtATime.generate("first", List.of(), userId));

        try {
            assertThat(inFlight.await(5, TimeUnit.SECONDS)).isTrue();

            assertThatThrownBy(() -> oneAtATime.generate("second", List.of(), userId))
                    .isInstanceOfSatisfying(ImageGenerationException.class, imageGenerationException ->
                            assertThat(imageGenerationException.getErrorCode()).isEqualTo(RATE_LIMITED));
        } finally {
            release.countDown();
            first.join();
        }
    }

    @Test
    void generate_releasesItsSlotWhenTheCallFails() {
        when(liteLlmImageClient.generate(eq("fails"), anyString(), any(), any()))
                .thenThrow(new ImageGenerationException(INVALID_PROMPT, "no"));

        assertThatThrownBy(() -> imageGenerationService.generate("fails", List.of(), userId))
                .isInstanceOf(ImageGenerationException.class);

        imageGenerationService.generate("succeeds", List.of(), userId);

        verify(liteLlmImageClient).generate("succeeds", "1344x768", LLM_API_KEY, userId.toString());
    }

    @Test
    void generateInChat_changingThePreviousImageSendsItAheadOfTheAttachmentsAndRecordsIt() {
        UUID chatId = UUID.randomUUID();
        PreviousImage previousImage = new PreviousImage(UUID.randomUUID(), "image/png", PNG_BYTES);
        ChatAttachment attached = attachment();
        when(generatedImageService.previousInChat(chatId)).thenReturn(Optional.of(previousImage));
        when(chatAttachmentService.attachments(eq(userId), anySet())).thenReturn(List.of(attached));

        imageGenerationService.generateInChat("tinted windows", List.of(attached.getId()), true, null, null, userId, chatId, null);

        verify(liteLlmImageClient).edit("tinted windows", List.of(previousImage, attached), null, LLM_API_KEY, userId.toString());

        ArgumentCaptor<ImageGenerationMetadata> metadata = ArgumentCaptor.forClass(ImageGenerationMetadata.class);
        verify(generatedImageService).store(eq(userId), eq(chatId), eq("tinted windows"), any(), any(), metadata.capture(),
                eq(List.of(attached.getId())));
        assertThat(metadata.getValue().previousImageId()).isEqualTo(previousImage.imageId());
    }

    /**
     * The model repeated the prompt of the image it was asked to change and left the change out.
     */
    @Test
    void generateInChat_aChangeCarriesTheUsersOwnWordsButStoresTheModelsPrompt() {
        UUID chatId = UUID.randomUUID();
        PreviousImage previousImage = new PreviousImage(UUID.randomUUID(), "image/png", PNG_BYTES);
        when(generatedImageService.previousInChat(chatId)).thenReturn(Optional.of(previousImage));

        imageGenerationService.generateInChat("A red pickup truck", List.of(), true, null, "Give it tinted Windows", userId, chatId, null);

        verify(liteLlmImageClient).edit("A red pickup truck" + System.lineSeparator() + "Requested change: Give it tinted Windows",
                List.of(previousImage), null, LLM_API_KEY, userId.toString());
        verify(generatedImageService).store(eq(userId), eq(chatId), eq("A red pickup truck"), any(), any(), any(), eq(List.of()));
    }

    @Test
    void withRequestedChange_doesNotRepeatWordsThePromptAlreadyHas() {
        assertThat(ImageGenerationService.withRequestedChange("give it tinted windows", " Give it tinted Windows "))
                .isEqualTo("give it tinted windows");
        assertThat(ImageGenerationService.withRequestedChange("a truck", " ")).isEqualTo("a truck");
    }

    @Test
    void generateInChat_aNewImageIsMadeFromTheModelsPromptAlone() {
        imageGenerationService.generateInChat("a boat", List.of(), false, null, "now a boat please", userId, UUID.randomUUID(), null);

        verify(liteLlmImageClient).generate("a boat", "1344x768", LLM_API_KEY, userId.toString());
    }

    @Test
    void generateInChat_aNewImageHasTheShapeAskedFor() {
        imageGenerationService.generateInChat("a lighthouse", List.of(), false, MediaOrientation.PORTRAIT, null, userId, UUID.randomUUID(), null);

        verify(liteLlmImageClient).generate("a lighthouse", "768x1344", LLM_API_KEY, userId.toString());
    }

    @Test
    void generateInChat_aPreviousImageIsRedrawnInAnotherShapeWhenOneIsAskedFor() throws IOException {
        assertThat(sizeSentForAPortraitImage(LANDSCAPE)).isEqualTo("1344x768");
    }

    @Test
    void generateInChat_aPreviousImageKeepsItsSizeWhenItAlreadyHasTheShapeOrNoneIsAskedFor() throws IOException {
        assertThat(sizeSentForAPortraitImage(MediaOrientation.PORTRAIT)).isNull();
        assertThat(sizeSentForAPortraitImage(null)).isNull();
    }

    private String sizeSentForAPortraitImage(MediaOrientation orientation) throws IOException {
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(768, 1344, BufferedImage.TYPE_INT_RGB), "png", png);

        UUID chatId = UUID.randomUUID();
        when(generatedImageService.previousInChat(chatId))
                .thenReturn(Optional.of(new PreviousImage(UUID.randomUUID(), "image/png", png.toByteArray())));
        clearInvocations(liteLlmImageClient);

        imageGenerationService.generateInChat("a bird", List.of(), true, orientation, null, userId, chatId, null);

        ArgumentCaptor<String> size = ArgumentCaptor.forClass(String.class);
        verify(liteLlmImageClient).edit(anyString(), anyList(), size.capture(), any(), any());

        return size.getValue();
    }

    @Test
    void generateInChat_changingAPreviousImageThatDoesNotExistGeneratesOne() {
        UUID chatId = UUID.randomUUID();
        when(generatedImageService.previousInChat(chatId)).thenReturn(Optional.empty());

        imageGenerationService.generateInChat("a truck", List.of(), true, null, null, userId, chatId, null);

        verify(liteLlmImageClient).generate("a truck", "1344x768", LLM_API_KEY, userId.toString());
    }

    @Test
    void generateInChat_aNewImageNeverLooksForAPreviousOne() {
        imageGenerationService.generateInChat("a boat", List.of(), false, null, null, userId, UUID.randomUUID(), null);

        verify(generatedImageService, never()).previousInChat(any());
        verify(liteLlmImageClient).generate("a boat", "1344x768", LLM_API_KEY, userId.toString());
    }

    /**
     * Chat is lenient: an id it cannot use is skipped, and the turn goes on without it.
     */
    @Test
    void generateInChat_skipsUnusableReferencesAndStoresAgainstTheChat() {
        UUID chatId = UUID.randomUUID();
        ChatAttachment usable = attachment();
        when(chatAttachmentService.attachments(eq(userId), anySet())).thenReturn(List.of(usable));

        imageGenerationService.generateInChat("p", List.of(UUID.randomUUID(), usable.getId()), false, null, null, userId, chatId, null);

        verify(liteLlmImageClient).edit("p", List.of(usable), null, LLM_API_KEY, userId.toString());
        verify(generatedImageService).store(eq(userId), eq(chatId), eq("p"), any(), any(), any(), eq(List.of(usable.getId())));
    }

    @Test
    void generateInChat_withNoUsableReferenceGeneratesFromThePromptAlone() {
        when(chatAttachmentService.attachments(eq(userId), anySet())).thenReturn(List.of());

        imageGenerationService.generateInChat("p", List.of(UUID.randomUUID()), false, null, null, userId, UUID.randomUUID(), null);

        verify(liteLlmImageClient).generate("p", "1344x768", LLM_API_KEY, userId.toString());
    }

    @Test
    void generateInChat_sendsAtMostTheServicesLimit() {
        List<ChatAttachment> seventeen = IntStream.rangeClosed(0, MAX_REFERENCE_IMAGES).mapToObj(_ -> attachment()).toList();
        when(chatAttachmentService.attachments(eq(userId), anySet())).thenReturn(seventeen);

        imageGenerationService.generateInChat("p", seventeen.stream().map(ChatAttachment::getId).toList(), false, null, null, userId,
                UUID.randomUUID(), null);

        verify(liteLlmImageClient).edit("p", seventeen.subList(0, MAX_REFERENCE_IMAGES), null, LLM_API_KEY, userId.toString());
    }

    /**
     * A user with no key is refused on the request thread, before the response commits, so the
     * caller gets the same 403 chat gives rather than a 200 stream carrying an error frame.
     */
    @SuppressWarnings("all")
    @Test
    void stream_forAUserWithNoKeyThrowsBeforeTheStreamStarts() {
        when(userLlmKeyService.requireKey(userId)).thenThrow(new LlmKeyMissingException());

        assertThatThrownBy(() -> imageGenerationService.stream("p", List.of(), userId))
                .isInstanceOf(LlmKeyMissingException.class);
    }

    @Test
    void stream_withoutImageProgressEmitsTheSavingFrameThenTheImage() {
        GeneratedImageSummary generatedImageSummary = summary();
        when(generatedImageService.store(any(), any(), any(), any(), any(), any(), any())).thenReturn(generatedImageSummary);

        StepVerifier.create(imageGenerationService.stream("a lighthouse", List.of(), userId))
                .expectNext(new ImageGenerationProgress(ImageGenerationProgress.SAVING, 99, "Saving the image"))
                .expectNext(generatedImageSummary)
                .verifyComplete();
    }

    @Test
    void stream_relaysTheImageServicesProgressWhileTheCallRuns() throws Exception {
        CountDownLatch progressRead = new CountDownLatch(2);
        ImageGenerationProgress generating = new ImageGenerationProgress("GENERATING", 40, "Generating, step 8 of 20");

        when(imageProgressClient.isEnabled()).thenReturn(true);
        when(imageProgressClient.read(userId.toString(), "a lighthouse")).thenAnswer(_ -> {
            progressRead.countDown();
            return Optional.of(generating);
        });
        when(liteLlmImageClient.generate(anyString(), anyString(), any(), any())).thenAnswer(_ -> {
            assertThat(progressRead.await(5, TimeUnit.SECONDS)).isTrue();
            return bytes("m");
        });

        StepVerifier.create(imageGenerationService.stream("a lighthouse", List.of(), userId))
                .expectNext(generating)
                .expectNext(new ImageGenerationProgress(ImageGenerationProgress.SAVING, 99, "Saving the image"))
                .assertNext(event -> assertThat(event).isInstanceOf(GeneratedImageSummary.class))
                .verifyComplete();
    }

    @Test
    void generateInChat_reportsProgressToTheCaller() throws Exception {
        CountDownLatch progressRead = new CountDownLatch(2);
        List<ImageGenerationProgress> reported = new java.util.concurrent.CopyOnWriteArrayList<>();
        ImageGenerationProgress queued = new ImageGenerationProgress("QUEUED", 10, "Waiting for the GPU (1 job ahead)");

        when(imageProgressClient.isEnabled()).thenReturn(true);
        when(imageProgressClient.read(any(), any())).thenAnswer(_ -> {
            progressRead.countDown();
            return Optional.of(queued);
        });
        when(liteLlmImageClient.generate(anyString(), anyString(), any(), any())).thenAnswer(_ -> {
            assertThat(progressRead.await(5, TimeUnit.SECONDS)).isTrue();
            return bytes("m");
        });

        imageGenerationService.generateInChat("p", List.of(), false, null, null, userId, UUID.randomUUID(), reported::add);

        assertThat(reported).first().isEqualTo(queued);
        assertThat(reported).last().extracting(ImageGenerationProgress::stage).isEqualTo(ImageGenerationProgress.SAVING);
    }

    @Test
    void generate_reportsNoProgressWhenNobodyListens() {
        imageGenerationService.generate("p", List.of(), userId);

        verifyNoInteractions(imageProgressClient);
    }

    @Test
    void stream_reportsAFailureAsAnErrorFrame() {
        when(liteLlmImageClient.generate(anyString(), anyString(), any(), any())).thenThrow(new ImageGenerationException(RATE_LIMITED, "busy"));

        StepVerifier.create(imageGenerationService.stream("p", List.of(), userId))
                .assertNext(event -> assertThat(event).isInstanceOfSatisfying(ImageGenerationFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo(RATE_LIMITED)))
                .verifyComplete();
    }

    /**
     * Nothing reports progress any more, so the deadline is absolute. A call that never returns still
     * ends the stream rather than leaving the client with a spinner.
     */
    @Test
    void stream_endsWithATimeoutWhenTheCallOutlivesTheDeadline() {
        ImageGenerationService impatient = service(1, Duration.ofMillis(10), Duration.ofMillis(10));
        CountDownLatch release = new CountDownLatch(1);

        when(liteLlmImageClient.generate(anyString(), anyString(), any(), any())).thenAnswer(_ -> {
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();

            return bytes("m");
        });

        try {
            StepVerifier.withVirtualTime(() -> impatient.stream("p", List.of(), userId))
                    .expectSubscription()
                    .thenAwait(Duration.ofMinutes(5))
                    .assertNext(event -> assertThat(event).isInstanceOfSatisfying(ImageGenerationFailure.class,
                            failure -> assertThat(failure.code()).isEqualTo(GENERATION_TIMEOUT)))
                    .verifyComplete();
        } finally {
            release.countDown();
        }
    }

    private ImageGenerationService service(int maxConcurrent, Duration admissionTimeout, Duration readTimeout) {
        return new ImageGenerationService(liteLlmImageClient, generatedImageService,
                new ReferenceImageResolver(chatAttachmentService), userLlmKeyService, userProfileService,
                maxConcurrent, admissionTimeout, readTimeout, MAX_REFERENCE_IMAGES, imageProgressClient, Duration.ofMillis(5));
    }

    private ChatAttachment attachment() {
        ChatAttachment chatAttachment = new ChatAttachment();
        chatAttachment.setId(UUID.randomUUID());
        chatAttachment.setUserId(userId);
        chatAttachment.setContentType("image/png");
        chatAttachment.setFileData(PNG_BYTES);

        return chatAttachment;
    }

    private static GeneratedImageBytes bytes(String model) {
        return new GeneratedImageBytes(PNG_BYTES, "image/png", 1024, 768, model);
    }

    private GeneratedImageSummary summary() {
        return new GeneratedImageSummary(UUID.randomUUID(), userId, null, "/images/x", null, "p",
                "solesonic-image (izzy-bot)", null, 1024, 768, null, 1.0, PNG_BYTES.length, ZonedDateTime.now(), List.of(), "image/png");
    }
}
