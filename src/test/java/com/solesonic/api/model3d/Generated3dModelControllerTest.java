package com.solesonic.api.model3d;

import com.solesonic.model.model3d.Generated3dModel;
import com.solesonic.model.model3d.Model3dErrorCode;
import com.solesonic.model.model3d.Model3dFormat;
import com.solesonic.model.model3d.Model3dKind;
import com.solesonic.model.model3d.Model3dStatus;
import com.solesonic.exception.model3d.Model3dGenerationException;
import com.solesonic.repository.model3d.Generated3dModelRepository;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.model3d.Generated3dModelService;
import com.solesonic.service.model3d.Model3dServiceClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class Generated3dModelControllerTest {

    private static final UUID USER = UUID.randomUUID();
    private static final UUID MODEL = UUID.randomUUID();
    private static final String URL = "/3d-models/" + MODEL;

    @Mock
    private Generated3dModelRepository generated3dModelRepository;
    @Mock
    private UserRequestContext userRequestContext;
    @Mock
    private Model3dServiceClient model3dServiceClient;

    @TempDir
    private Path tempDir;

    private final Generated3dModel model = new Generated3dModel();
    private Generated3dModelService generated3dModelService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        model.setId(MODEL);
        model.setUserId(USER);
        model.setKind(Model3dKind.PART);
        model.setPrompt("a plate");
        model.setProviderModelId(UUID.randomUUID());
        model.setStatus(Model3dStatus.IN_PROGRESS);
        model.setProgress(10);
        lenient().when(userRequestContext.getUserId()).thenReturn(USER);
        lenient().when(generated3dModelRepository.findByIdAndUserId(MODEL, USER)).thenReturn(Optional.of(model));

        generated3dModelService = new Generated3dModelService(generated3dModelRepository, userRequestContext, model3dServiceClient, tempDir, "/izzybot");
        mockMvc = MockMvcBuilders.standaloneSetup(new Generated3dModelController(generated3dModelService)).build();
    }

    @Test
    void aPendingModelCarriesTheServicesLiveProgress() throws Exception {
        when(model3dServiceClient.retrieve(model.getProviderModelId()))
                .thenReturn(new Model3dServiceClient.ProviderModel(MODEL, "in_progress", 40, "Building the part", null, null))
                .thenThrow(new Model3dGenerationException(Model3dErrorCode.BACKEND_UNAVAILABLE));

        mockMvc.perform(get(URL + "/metadata"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("part"))
                .andExpect(jsonPath("$.status").value("in_progress"))
                .andExpect(jsonPath("$.progress").value(40))
                .andExpect(jsonPath("$.progressMessage").value("Building the part"))
                .andExpect(jsonPath("$.formats[1]").value("3mf"))
                .andExpect(jsonPath("$.contentUrl").value("/izzybot" + URL + "/content"));

        mockMvc.perform(get(URL + "/metadata")).andExpect(jsonPath("$.progress").value(10));
    }

    @Test
    void servesTheFilesOfAFinishedModel() throws Exception {
        mockMvc.perform(get(URL + "/content")).andExpect(status().isConflict());

        model.setStatus(Model3dStatus.COMPLETED);
        Files.writeString(tempDir.resolve(MODEL + ".stl"), "solid");
        Files.writeString(tempDir.resolve(MODEL + ".step"), "ISO");

        mockMvc.perform(get(URL + "/content")).andExpect(status().isOk())
                .andExpect(content().contentType("model/stl")).andExpect(content().string("solid"))
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"" + MODEL + ".stl\""));
        mockMvc.perform(get(URL + "/content?format=step")).andExpect(content().string("ISO"));
        mockMvc.perform(get(URL + "/content?format=exe")).andExpect(status().isBadRequest());

        model.setKind(Model3dKind.SCULPT);
        mockMvc.perform(get(URL + "/content?format=step")).andExpect(status().isNotFound());
    }

    @Test
    void hidesAnotherUsersModel() throws Exception {
        when(userRequestContext.getUserId()).thenReturn(UUID.randomUUID());

        mockMvc.perform(get(URL + "/metadata")).andExpect(status().isNotFound());
        mockMvc.perform(get(URL + "/content")).andExpect(status().isNotFound());
    }

    @Test
    void deletingAChatDeletesItsFiles() throws Exception {
        UUID chatId = UUID.randomUUID();
        when(generated3dModelRepository.findByChatId(chatId)).thenReturn(List.of(model));
        for (Model3dFormat format : Model3dFormat.values()) {
            Files.writeString(generated3dModelService.filePath(MODEL, format), "x");
        }

        generated3dModelService.deleteForChat(chatId);

        assertThat(tempDir).isEmptyDirectory();
    }
}
