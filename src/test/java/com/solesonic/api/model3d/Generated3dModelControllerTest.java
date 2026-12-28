package com.solesonic.api.model3d;

import com.solesonic.model.model3d.Generated3dModel;
import com.solesonic.model.model3d.Model3dErrorCode;
import com.solesonic.model.model3d.Model3dFormat;
import com.solesonic.model.model3d.Model3dKind;
import com.solesonic.model.model3d.Model3dStatus;
import com.solesonic.exception.model3d.Model3dGenerationException;
import com.solesonic.model.user.UserFilter;
import com.solesonic.repository.model3d.Generated3dModelRepository;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.model3d.Generated3dModelService;
import com.solesonic.service.model3d.Model3dServiceClient;
import com.solesonic.service.user.UserProfileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.web.PageableHandlerMethodArgumentResolver;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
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
    private UserProfileService userProfileService;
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

        generated3dModelService = new Generated3dModelService(generated3dModelRepository, userRequestContext, userProfileService, model3dServiceClient, tempDir, "/izzybot");
        mockMvc = MockMvcBuilders.standaloneSetup(new Generated3dModelController(generated3dModelService))
                .setCustomArgumentResolvers(new PageableHandlerMethodArgumentResolver()).build();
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
        mockMvc.perform(get(URL + "/thumbnail")).andExpect(status().isNotFound());
    }

    @Test
    void listsTheCallersOwnModels() throws Exception {
        PageRequest page = PageRequest.of(1, 5);
        when(generated3dModelRepository.findByUserIdOrderByCreatedDesc(USER, page)).thenReturn(new PageImpl<>(List.of(model), page, 6));

        mockMvc.perform(get("/3d-models?page=1&size=5&sort=prompt")).andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].modelId").value(MODEL.toString()))
                .andExpect(jsonPath("$.content[0].username").isEmpty())
                .andExpect(jsonPath("$.page.totalPages").value(2));
    }

    @Test
    void listsEveryonesModelsWithTheirOwnersForAdmins() throws Exception {
        PageRequest page = PageRequest.of(0, 20);
        when(userProfileService.filter(null, null)).thenReturn(new UserFilter(null, false));
        when(userProfileService.usernames(List.of(USER))).thenReturn(Map.of(USER, "ada"));
        when(generated3dModelRepository.findAllByOrderByCreatedDesc(page)).thenReturn(new PageImpl<>(List.of(model), page, 1));

        mockMvc.perform(get("/3d-models/admin")).andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].userId").value(USER.toString()))
                .andExpect(jsonPath("$.content[0].username").value("ada"));
    }

    @Test
    void drawsAThumbnailOnceAndDeletesItWithTheModel() throws Exception {
        mockMvc.perform(get(URL + "/thumbnail")).andExpect(status().isConflict());

        model.setStatus(Model3dStatus.COMPLETED);
        Path stl = Files.write(tempDir.resolve(MODEL + ".stl"), oneTriangleStl());
        Path thumbnail = tempDir.resolve(MODEL + ".png");

        mockMvc.perform(get(URL + "/thumbnail")).andExpect(status().isOk()).andExpect(content().contentType(MediaType.IMAGE_PNG));
        assertThat(thumbnail).isNotEmptyFile();

        Files.writeString(thumbnail, "kept");
        mockMvc.perform(get(URL + "/thumbnail")).andExpect(content().string("kept"));

        when(generated3dModelRepository.findById(MODEL)).thenReturn(Optional.of(model));
        mockMvc.perform(get("/3d-models/admin/" + MODEL + "/thumbnail")).andExpect(content().string("kept"));

        Files.delete(thumbnail);
        Files.writeString(stl, "not an STL");
        mockMvc.perform(get(URL + "/thumbnail")).andExpect(status().isNotFound());

        Files.writeString(thumbnail, "kept");
        mockMvc.perform(delete(URL)).andExpect(status().isNoContent());
        assertThat(tempDir).isEmptyDirectory();
    }

    private static byte[] oneTriangleStl() {
        ByteBuffer bytes = ByteBuffer.allocate(134).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(80, 1);
        bytes.putFloat(84 + 24, 10).putFloat(84 + 36, 10).putFloat(84 + 40, 10);

        return bytes.array();
    }

    @Test
    void renamesAModel() throws Exception {
        when(generated3dModelRepository.save(model)).thenReturn(model);

        mockMvc.perform(patch(URL).contentType(MediaType.APPLICATION_JSON).content("{\"name\": \" Plate \"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Plate"));
        mockMvc.perform(patch(URL).contentType(MediaType.APPLICATION_JSON).content("{\"name\": \" \"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void deletesAModelWithItsFiles() throws Exception {
        Files.writeString(generated3dModelService.filePath(MODEL, Model3dFormat.STL), "x");

        mockMvc.perform(delete(URL)).andExpect(status().isNoContent());

        verify(generated3dModelRepository).deleteAll(List.of(model));
        assertThat(tempDir).isEmptyDirectory();
    }

    @Test
    void anAdminManagesAnotherUsersModelThroughTheAdminPathsOnly() throws Exception {
        String adminUrl = "/3d-models/admin/" + MODEL;
        when(userRequestContext.getUserId()).thenReturn(UUID.randomUUID());
        when(generated3dModelRepository.findById(MODEL)).thenReturn(Optional.of(model));
        when(generated3dModelRepository.save(model)).thenReturn(model);
        when(userProfileService.usernames(List.of(USER))).thenReturn(Map.of(USER, "ada"));
        model.setStatus(Model3dStatus.COMPLETED);
        Files.writeString(tempDir.resolve(MODEL + ".stl"), "solid");

        mockMvc.perform(patch(URL).contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"x\"}")).andExpect(status().isNotFound());
        mockMvc.perform(delete(URL)).andExpect(status().isNotFound());
        verify(generated3dModelRepository, never()).deleteAll(any());

        mockMvc.perform(get(adminUrl + "/content")).andExpect(status().isOk()).andExpect(content().string("solid"));
        mockMvc.perform(patch(adminUrl).contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"Plate\"}"))
                .andExpect(jsonPath("$.name").value("Plate")).andExpect(jsonPath("$.username").value("ada"));
        mockMvc.perform(delete(adminUrl)).andExpect(status().isNoContent());
        assertThat(tempDir).isEmptyDirectory();
    }

    @Test
    void theAdminPathsAreForImageAdminsOnly() {
        assertThat(Arrays.stream(Generated3dModelController.class.getDeclaredMethods())
                .filter(method -> List.of("listAll", "contentAny", "thumbnailAny", "renameAny", "deleteAny").contains(method.getName())))
                .hasSize(5)
                .allSatisfy(method -> assertThat(method.getAnnotation(PreAuthorize.class).value()).isEqualTo("hasRole('image-admin')"));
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
