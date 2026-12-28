package com.solesonic.api.memory;

import com.solesonic.exception.handler.AttachmentExceptionHandler;
import com.solesonic.model.memory.MemoryCategorySummary;
import com.solesonic.model.memory.MemoryKind;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.memory.MemoryCategoryAdminService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Set;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Routing and response shapes of {@code /memory-categories}. The gate is
 * {@link MemoryMethodSecurityTest}'s.
 */
@ExtendWith(MockitoExtension.class)
class MemoryCategoryControllerTest {

    @Mock
    private MemoryCategoryAdminService memoryCategoryAdminService;

    @Mock
    private UserRequestContext userRequestContext;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new MemoryCategoryController(memoryCategoryAdminService, userRequestContext))
                .setControllerAdvice(new AttachmentExceptionHandler())
                .build();
    }

    @Test
    void listsCategories() throws Exception {
        when(memoryCategoryAdminService.list()).thenReturn(List.of(
                new MemoryCategorySummary("tv", Set.of(MemoryKind.FACT), false),
                new MemoryCategorySummary("work", Set.of(), true)));

        mockMvc.perform(get("/memory-categories"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].path").value("tv"))
                .andExpect(jsonPath("$[0].kinds[0]").value("FACT"))
                .andExpect(jsonPath("$[0].adminAdded").value(false))
                .andExpect(jsonPath("$[1].kinds").isEmpty())
                .andExpect(jsonPath("$[1].adminAdded").value(true));
    }

    @Test
    void addsACategory() throws Exception {
        when(memoryCategoryAdminService.add("TV")).thenReturn(new MemoryCategorySummary("tv", Set.of(), true));

        mockMvc.perform(post("/memory-categories").contentType(MediaType.APPLICATION_JSON).content("{\"path\":\"TV\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.path").value("tv"));
    }

    @Test
    void refusesWithTheMessageToShow() throws Exception {
        when(memoryCategoryAdminService.add("tv"))
                .thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, "The category 'tv' already exists"));

        mockMvc.perform(post("/memory-categories").contentType(MediaType.APPLICATION_JSON).content("{\"path\":\"tv\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("The category 'tv' already exists"));
    }

    @Test
    void renamesAndMerges() throws Exception {
        String move = "{\"from\":\"tv\",\"to\":\"television\"}";

        mockMvc.perform(post("/memory-categories/rename").contentType(MediaType.APPLICATION_JSON).content(move))
                .andExpect(status().isNoContent());
        mockMvc.perform(post("/memory-categories/merge").contentType(MediaType.APPLICATION_JSON).content(move))
                .andExpect(status().isNoContent());

        verify(memoryCategoryAdminService).rename("tv", "television");
        verify(memoryCategoryAdminService).merge("tv", "television");
    }
}
