package com.solesonic.api.chat;

import com.solesonic.model.chat.RecipeCatalogRequest;
import com.solesonic.service.chat.RecipeCatalogService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.UUID;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RecipeCatalogControllerTest {
    @Test
    void addsTheCard() throws Exception {
        RecipeCatalogService recipeCatalogService = mock(RecipeCatalogService.class);
        UUID chatId = UUID.randomUUID();

        MockMvcBuilders.standaloneSetup(new RecipeCatalogController(recipeCatalogService)).build()
                .perform(post("/catalog/recipes")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"chatId\":\"" + chatId + "\",\"cardId\":\"card-1\"}"))
                .andExpect(status().isNoContent());

        verify(recipeCatalogService).add(new RecipeCatalogRequest(chatId, "card-1"));
    }
}
