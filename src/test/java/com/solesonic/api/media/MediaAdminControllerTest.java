package com.solesonic.api.media;

import com.solesonic.model.media.MediaOwner;
import com.solesonic.service.media.MediaOwnerService;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class MediaAdminControllerTest {

    private static final UUID ADA = UUID.fromString("00000000-0000-0000-0000-0000000000a1");

    @Test
    void listsMediaOwners() throws Exception {
        MediaOwnerService mediaOwnerService = mock(MediaOwnerService.class);
        when(mediaOwnerService.owners()).thenReturn(List.of(new MediaOwner(ADA, "ada")));
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new MediaAdminController(mediaOwnerService)).build();

        mockMvc.perform(get("/media/admin/owners"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].userId").value(ADA.toString()))
                .andExpect(jsonPath("$[0].username").value("ada"));
    }

    @Test
    void isForImageAdminsOnly() throws Exception {
        PreAuthorize preAuthorize = MediaAdminController.class.getMethod("owners").getAnnotation(PreAuthorize.class);

        assertThat(preAuthorize.value()).isEqualTo("hasRole('image-admin')");
    }
}
