package com.solesonic.api.push;

import com.solesonic.exception.handler.PushExceptionHandler;
import com.solesonic.service.push.PushPresenceService;
import com.solesonic.service.security.ResourceOwnershipService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PushPresenceControllerTest {
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID OTHER_USER_ID = UUID.randomUUID();
    private static final UUID CHAT_ID = UUID.randomUUID();
    private static final UUID VIEWER_ID = UUID.randomUUID();
    private static final String PATH = "/users/{userId}/push-presence/{chatId}/viewers/{viewerId}";

    @Mock
    private PushPresenceService pushPresenceService;

    @Mock
    private ResourceOwnershipService resourceOwnershipService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .standaloneSetup(new PushPresenceController(pushPresenceService, resourceOwnershipService))
                .setControllerAdvice(new PushExceptionHandler())
                .build();

        when(resourceOwnershipService.isOwner(eq(USER_ID), any())).thenReturn(true);
        when(resourceOwnershipService.isOwner(eq(OTHER_USER_ID), any())).thenReturn(false);
        when(pushPresenceService.view(any(), any(), any())).thenReturn(Mono.empty());
        when(pushPresenceService.leave(any(), any(), any())).thenReturn(Mono.empty());
        when(pushPresenceService.heartbeat()).thenReturn(Duration.ofSeconds(15));
    }

    @Test
    void aViewerReportsItselfAndIsToldWhenToReportAgain() throws Exception {
        mockMvc.perform(put(PATH, USER_ID, CHAT_ID, VIEWER_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.heartbeatSeconds").value(15));

        verify(pushPresenceService).view(USER_ID, CHAT_ID, VIEWER_ID);
    }

    @Test
    void aViewerLeaves() throws Exception {
        mockMvc.perform(delete(PATH, USER_ID, CHAT_ID, VIEWER_ID))
                .andExpect(status().isNoContent());

        verify(pushPresenceService).leave(USER_ID, CHAT_ID, VIEWER_ID);
    }

    @Test
    void nobodyCanSetAnotherUsersPresence() throws Exception {
        mockMvc.perform(put(PATH, OTHER_USER_ID, CHAT_ID, VIEWER_ID))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete(PATH, OTHER_USER_ID, CHAT_ID, VIEWER_ID))
                .andExpect(status().isNotFound());

        verifyNoInteractions(pushPresenceService);
    }
}
