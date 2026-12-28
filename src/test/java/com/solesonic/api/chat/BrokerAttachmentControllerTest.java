package com.solesonic.api.chat;

import com.solesonic.exception.handler.AttachmentExceptionHandler;
import com.solesonic.exception.handler.BrokerAttachmentExceptionHandler;
import com.solesonic.exception.handler.ExceptionService;
import com.solesonic.exception.handler.GeneralExceptionHandler;
import com.solesonic.identity.BrokerAccess;
import com.solesonic.model.chat.attachment.ChatAttachment;
import com.solesonic.service.chat.attachment.AttachmentContentCheck;
import com.solesonic.service.chat.attachment.ChatAttachmentService;
import com.solesonic.service.security.SecurityEventLogger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * With method security on and the broker mode off, so that what refuses a token is the endpoint's own rule.
 */
@SpringJUnitConfig(BrokerAttachmentControllerTest.Config.class)
class BrokerAttachmentControllerTest {
    private static final UUID USER = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID FILE = UUID.fromString("20000000-0000-0000-0000-000000000001");
    private static final String BROKER = "solesonic-mcp-token-broker";

    @Configuration
    @EnableMethodSecurity
    static class Config {
        @Bean
        ChatAttachmentService chatAttachmentService() {
            return mock(ChatAttachmentService.class);
        }

        @Bean
        BrokerAccess brokerAccess() {
            return new BrokerAccess("off", Set.of(BROKER), "token-broker");
        }

        @Bean
        BrokerAttachmentController brokerAttachmentController(ChatAttachmentService chatAttachmentService) {
            return new BrokerAttachmentController(chatAttachmentService, new AttachmentContentCheck());
        }
    }

    @Autowired
    private ChatAttachmentService chatAttachmentService;

    @Autowired
    private BrokerAttachmentController controller;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        reset(chatAttachmentService);
        //In production's order, with the catch-all that answers 200 last.
        List<Object> ordered = new ArrayList<>(List.of(
                new GeneralExceptionHandler(new ExceptionService(), mock(SecurityEventLogger.class)),
                new BrokerAttachmentExceptionHandler(), new AttachmentExceptionHandler()));
        AnnotationAwareOrderComparator.sort(ordered);
        Object[] advices = ordered.toArray();
        mockMvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(advices).build();
        signIn(BROKER, "token-broker");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void theOwnersFileIsServedWithItsTypeLengthAndName() throws Exception {
        stored("résumé notes.log", "text/plain", "started\n");

        mockMvc.perform(request())
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/plain"))
                .andExpect(header().string("Content-Length", "8"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Disposition",
                        org.hamcrest.Matchers.containsString("filename*=UTF-8''r%C3%A9sum%C3%A9%20notes.log")))
                .andExpect(content().bytes("started\n".getBytes(StandardCharsets.UTF_8)));

        verify(chatAttachmentService).getOwned(FILE, USER);
    }

    @Test
    void anotherUsersOrAMissingFileIsNotFound() throws Exception {
        when(chatAttachmentService.getOwned(FILE, USER))
                .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Attachment not found"));

        mockMvc.perform(request()).andExpect(status().isNotFound());
    }

    @Test
    void anUnexpectedFailureIsABareServerErrorAndNeverA200() throws Exception {
        when(chatAttachmentService.getOwned(FILE, USER)).thenThrow(new IllegalStateException("db-host refused"));

        mockMvc.perform(request()).andExpect(status().isInternalServerError()).andExpect(content().string(""));
    }

    @Test
    void aMalformedIdIsABadRequest() throws Exception {
        mockMvc.perform(get("/broker/attachments/not-an-id")
                .principal(SecurityContextHolder.getContext().getAuthentication())).andExpect(status().isBadRequest());
    }

    @Test
    void aFileWithoutANameIsStillServedWithOne() throws Exception {
        stored(null, "text/plain", "started\n");

        mockMvc.perform(request()).andExpect(status().isOk()).andExpect(header().string("Content-Disposition",
                org.hamcrest.Matchers.containsString("filename")));
    }

    @Test
    void anEmptyOrMismatchedFileIsUnprocessableWithAReason() throws Exception {
        stored("photo.png", "image/png", "");
        mockMvc.perform(request())
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.message").value("photo.png is empty"));

        stored("photo.png", "image/png", "not an image");
        mockMvc.perform(request())
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("photo.png")));
    }

    @Test
    void anyTokenButTheMcpServersDelegatedOneIsRefused() {
        for (String[] token : new String[][]{{BROKER, "account"}, {"solesonic-llm-ui", "token-broker"}}) {
            signIn(token[0], token[1]);

            assertThatThrownBy(() -> controller.download(FILE,
                    (JwtAuthenticationToken) SecurityContextHolder.getContext().getAuthentication()))
                    .isInstanceOf(AccessDeniedException.class);
        }

        verify(chatAttachmentService, never()).getOwned(any(), any());
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request() {
        return get("/broker/attachments/{id}", FILE).principal(SecurityContextHolder.getContext().getAuthentication());
    }

    private void stored(String fileName, String contentType, String content) {
        ChatAttachment attachment = new ChatAttachment();
        attachment.setFileName(fileName);
        attachment.setContentType(contentType);
        attachment.setFileData(content.getBytes(StandardCharsets.UTF_8));
        doReturn(attachment).when(chatAttachmentService).getOwned(FILE, USER);
    }

    private static void signIn(String azp, String audience) {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "ES256").subject(USER.toString())
                .claim("azp", azp).audience(List.of(audience)).build();
        //The service role alone is never enough here, unlike minting with the mode off.
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_token-mint-jira"))));
    }
}
