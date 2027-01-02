package com.solesonic.service.routing;

import com.solesonic.exception.model3d.Model3dServiceException;
import com.solesonic.model.chat.attachment.ChatAttachment;
import com.solesonic.model.chat.attachment.ChatAttachmentSummary;
import com.solesonic.service.chat.ChatMessageService;
import com.solesonic.service.chat.attachment.ChatAttachmentService;
import com.solesonic.service.image.ReferenceImageResolver;
import com.solesonic.service.model3d.Generated3dModelService;
import com.solesonic.service.model3d.Model3dServiceClient;
import com.solesonic.service.routing.Intent.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

/**
 * What each expert asks of a message and is told of the chat.
 */
@ExtendWith(MockitoExtension.class)
class ExpertRoutesTest {

    private static final UUID CHAT_ID = UUID.randomUUID();
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID FILE_ID = UUID.randomUUID();
    private static final UUID MADE_ID = UUID.randomUUID();
    private static final List<Map<String, String>> CONVERSATION = List.of(Map.of("role", "assistant", "text", "Created IB-217"));

    @Mock
    private ChatMessageService chatMessageService;

    @InjectMocks
    private ChatContext chatContext;

    @Mock
    private Generated3dModelService generated3dModelService;

    @Mock
    private ChatAttachmentService chatAttachmentService;

    @Mock
    private Model3dServiceClient model3dServiceClient;

    private Model3dExpert model3d() {
        return new Model3dExpert(generated3dModelService, chatAttachmentService, chatContext, new ReferenceImageResolver(chatAttachmentService), model3dServiceClient);
    }

    private static RoutingTurn turn(String message, UUID... attachmentIds) {
        return new RoutingTurn(CHAT_ID, USER_ID, message, Set.of(attachmentIds), null, false);
    }

    private static ChatAttachmentSummary file(UUID id, String fileName, String contentType) {
        return new ChatAttachmentSummary(id, UUID.randomUUID(), fileName, null, contentType, 2048L, false, null, true, null);
    }

    private void theChatHasAModelAndAnUploadedFile() {
        when(generated3dModelService.completedForChat(CHAT_ID, USER_ID)).thenReturn(List.of(
                new Model3dServiceClient.ChatModel(MADE_ID, "sculpt", "A wrist rest", List.of(80.0, 40.0, 20.0))));
        when(chatAttachmentService.forChat(CHAT_ID)).thenReturn(List.of(file(UUID.randomUUID(), "notes.pdf", "application/pdf"),
                file(FILE_ID, "clip.step", "model/step")));
    }

    /** The measured thresholds: changing one here means measuring again. */
    @Test
    void theIntentsOfEachExpert() {
        assertThat(new JiraExpert(chatContext).intents(turn("x"))).extracting(Intent::id, Intent::threshold, Intent::kind)
                .containsExactly(tuple("jira", 0.5, Kind.MATCH), tuple("feature", 0.7, Kind.MATCH));
        assertThat(new GithubExpert(chatContext).intents(turn("x"))).extracting(Intent::id, Intent::threshold, Intent::kind)
                .containsExactly(tuple("github", 0.52, Kind.MATCH), tuple("suite", 0.55, Kind.MATCH), tuple("deploy", 0.5, Kind.VETO));
        assertThat(new NbaExpert().intents(turn("x"))).extracting(Intent::id, Intent::threshold, Intent::kind)
                .containsExactly(tuple("nba", 0.5, Kind.MATCH));
        assertThat(new NetworkExpert().intents(turn("x"))).extracting(Intent::id, Intent::threshold, Intent::kind)
                .containsExactly(tuple("network", 0.4, Kind.MATCH), tuple("activity", 0.4, Kind.MATCH));
    }

    @Test
    void theNetworkAgentGetsNoMessageWithAFile() {
        assertThat(new NetworkExpert().agentName()).isEqualTo("network");
        assertThat(new NetworkExpert().intents(turn("who is online?", FILE_ID))).isEmpty();
    }

    @Test
    void theNbaAgentGetsNoMessageWithAFileAndIsToldNothing() {
        assertThat(new NbaExpert().intents(turn("standings", FILE_ID))).isEmpty();
        assertThat(new NbaExpert().context(turn("standings"))).isEmpty();
    }

    @Test
    void onlyTheGithubAgentIsLeftOutOfTheCommands() {
        assertThat(new GithubExpert(chatContext).offeredAsCommand()).isFalse();
        assertThat(new JiraExpert(chatContext).offeredAsCommand()).isTrue();
    }

    @Test
    void anExpertThatTakesPartIsToldTheConversationAndTheLatestFiles() {
        when(chatMessageService.conversationSoFar(CHAT_ID)).thenReturn(CONVERSATION);
        when(chatMessageService.latestAttachments(CHAT_ID, USER_ID)).thenReturn(List.of(file(FILE_ID, "trace.log", "text/plain")));

        Map<String, Object> told = Map.of("solesonic/conversation", CONVERSATION, "solesonic/attachments", List.of(
                Map.of("id", FILE_ID.toString(), "fileName", "trace.log", "contentType", "text/plain", "sizeBytes", 2048L)));

        assertThat(new JiraExpert(chatContext).context(turn("IB-42"))).isEqualTo(told);
        assertThat(new GithubExpert(chatContext).context(turn("octo/app"))).isEqualTo(told);
    }

    @Test
    void whatThereIsNoneOfIsLeftOut() {
        assertThat(new JiraExpert(chatContext).context(turn("make a story"))).isEmpty();
    }

    @Test
    void onceTheChatHasModelsThe3dExpertIsAskedAboutAChangeToOneToo() {
        assertThat(model3d().intents(turn("remove the cord"))).extracting(Intent::question, Intent::state)
                .containsExactly(tuple(Model3dExpert.MODEL_3D_REQUEST, Map.of()));

        theChatHasAModelAndAnUploadedFile();

        assertThat(model3d().intents(turn("remove the cord"))).extracting(Intent::question, Intent::state)
                .containsExactly(tuple(Model3dExpert.MODEL_3D_REQUEST_OR_CHANGE, Map.of("models", List.of("A wrist rest", "clip.step"))));
    }

    @Test
    void the3dExpertClaimsAnAttachedModelFileAndNoOther() {
        theChatHasAModelAndAnUploadedFile();

        assertThat(model3d().claims(turn("", FILE_ID))).isTrue();
        assertThat(model3d().claims(turn("", UUID.randomUUID()))).isFalse();
    }

    private void theChatHasAPicture() {
        ChatAttachment picture = new ChatAttachment();
        picture.setId(FILE_ID);
        picture.setContentType("image/jpeg");
        picture.setFileData(new byte[]{1});
        when(chatAttachmentService.latestForChat(CHAT_ID, USER_ID)).thenReturn(List.of(file(FILE_ID, "bell.jpg", "image/jpeg")));
        when(chatAttachmentService.attachments(USER_ID, Set.of(FILE_ID))).thenReturn(List.of(picture));
    }

    @Test
    void the3dExpertCanLookAtTheChatsPictures() {
        UUID picturesId = UUID.randomUUID();
        theChatHasAPicture();
        when(model3dServiceClient.keepPictures(anyList())).thenReturn(picturesId);

        assertThat(model3d().context(turn("a new clamp for this"))).isEqualTo(Map.of("solesonic/pictures", picturesId.toString()));
    }

    @Test
    void the3dExpertGetsTheMessageAlsoWhenThePicturesCantBeKept() {
        theChatHasAPicture();
        when(model3dServiceClient.keepPictures(anyList())).thenThrow(new Model3dServiceException("down", null, null));

        assertThat(model3d().context(turn("a new clamp for this"))).isEmpty();
    }

    @Test
    void the3dExpertIsToldWhichModelsItCanChange() {
        theChatHasAModelAndAnUploadedFile();

        assertThat(model3d().context(turn("make it wider"))).isEqualTo(Map.of("solesonic/models", List.of(
                Map.of("id", MADE_ID.toString(), "uploaded", false, "description", "A wrist rest", "kind", "sculpt", "dimensionsMm", List.of(80.0, 40.0, 20.0)),
                Map.of("id", FILE_ID.toString(), "uploaded", true, "description", "clip.step"))));
    }
}
