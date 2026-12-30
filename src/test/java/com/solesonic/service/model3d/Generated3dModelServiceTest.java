package com.solesonic.service.model3d;

import com.solesonic.exception.model3d.Model3dServiceException;
import com.solesonic.model.model3d.Generated3dModel;
import com.solesonic.repository.model3d.Generated3dModelRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class Generated3dModelServiceTest {

    private final UUID chatId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID messageId = UUID.randomUUID();
    private final UUID box = UUID.randomUUID();
    private final UUID lid = UUID.randomUUID();

    @Mock
    private Generated3dModelRepository generated3dModelRepository;

    @Mock
    private Model3dServiceClient model3dServiceClient;

    @InjectMocks
    private Generated3dModelService generated3dModelService;

    @Test
    void historyShowsWhatTheServiceSaysAndLeavesOutWhatIsGone() {
        Map<String, Object> summary = Map.of("modelId", box.toString(), "status", "completed");
        when(generated3dModelRepository.findBoundByChatId(chatId)).thenReturn(List.of(link(box), link(lid)));
        when(model3dServiceClient.models(List.of(box, lid))).thenReturn(List.of(summary));

        assertThat(generated3dModelService.byMessageId(chatId)).isEqualTo(Map.of(messageId, List.of(summary)));
    }

    @Test
    void whileTheServiceIsDownHistoryKeepsTheIds() {
        when(generated3dModelRepository.findBoundByChatId(chatId)).thenReturn(List.of(link(box)));
        when(model3dServiceClient.models(List.of(box))).thenThrow(down());

        assertThat(generated3dModelService.byMessageId(chatId)).isEqualTo(Map.of(messageId, List.of(Map.of("modelId", box))));
    }

    @Test
    void aChatWithoutModelsDoesNotAskTheService() {
        assertThat(generated3dModelService.byMessageId(chatId)).isEmpty();
        assertThat(generated3dModelService.completedForChat(chatId, userId)).isEmpty();
        verifyNoInteractions(model3dServiceClient);
    }

    @Test
    void piecesAreRecordedInTheirOrder() {
        generated3dModelService.record(userId, chatId, List.of(box, lid));

        ArgumentCaptor<List<Generated3dModel>> saved = ArgumentCaptor.captor();
        verify(generated3dModelRepository).saveAll(saved.capture());
        assertThat(saved.getValue()).extracting(Generated3dModel::getId).containsExactly(box, lid);
        assertThat(saved.getValue().getFirst().getCreated()).isBefore(saved.getValue().getLast().getCreated());
    }

    @Test
    void deletingAChatDeletesItsModelsAndDoesNotFailWithTheService() {
        List<Generated3dModel> links = List.of(link(box), link(lid));
        when(generated3dModelRepository.findByChatId(chatId)).thenReturn(links);

        generated3dModelService.deleteForChat(chatId);

        verify(model3dServiceClient).delete(box);
        verify(model3dServiceClient).delete(lid);

        doThrow(down()).when(model3dServiceClient).delete(box);
        generated3dModelService.deleteForChat(chatId);
    }

    private static Model3dServiceException down() {
        return new Model3dServiceException("down", null, null);
    }

    private Generated3dModel link(UUID modelId) {
        Generated3dModel generated3dModel = new Generated3dModel();
        generated3dModel.setId(modelId);
        generated3dModel.setChatMessageId(messageId);
        return generated3dModel;
    }
}
