package com.solesonic.api.scheduled;

import com.solesonic.exception.handler.ScheduledActionExceptionHandler;
import com.solesonic.model.scheduled.ActionRepeat;
import com.solesonic.model.scheduled.ScheduledActionUpdateRequest;
import com.solesonic.service.scheduled.ScheduledActionService;
import com.solesonic.service.security.ResourceOwnershipService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ScheduledActionControllerTest {
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID ACTION_ID = UUID.randomUUID();

    private final ScheduledActionService service = mock();
    private final ResourceOwnershipService ownership = mock();
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new ScheduledActionController(service, ownership))
                .setControllerAdvice(new ScheduledActionExceptionHandler())
                .build();
        when(ownership.isOwner(eq(USER_ID), any())).thenReturn(true);
    }

    @Test
    void anotherUsersPathIsNotFound() throws Exception {
        mockMvc.perform(get("/users/{userId}/scheduled-actions", UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACTION_NOT_FOUND"));

        verifyNoInteractions(service);
    }

    @Test
    void readsALocalTimeAsTheBrowsersInputSendsIt() throws Exception {
        mockMvc.perform(patch("/users/{userId}/scheduled-actions/{id}", USER_ID, ACTION_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"startsAt\":\"2027-01-15T07:00\",\"repeats\":\"WEEKDAYS\"}"))
                .andExpect(status().isOk());

        verify(service).update(eq(USER_ID), eq(ACTION_ID),
                eq(new ScheduledActionUpdateRequest(null, null, LocalDateTime.parse("2027-01-15T07:00"), ActionRepeat.WEEKDAYS, null)), any());
    }

    @Test
    void deletes() throws Exception {
        mockMvc.perform(delete("/users/{userId}/scheduled-actions/{id}", USER_ID, ACTION_ID)).andExpect(status().isNoContent());

        verify(service).delete(USER_ID, ACTION_ID);
    }
}
