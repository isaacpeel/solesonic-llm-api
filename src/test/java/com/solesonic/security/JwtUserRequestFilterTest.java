package com.solesonic.security;

import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.user.UserProfileService;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * An exchanged token carries no profile claims, so the broker's file endpoint must not record one from it.
 */
class JwtUserRequestFilterTest {
    private static final UUID USER = UUID.fromString("10000000-0000-0000-0000-000000000001");

    private final UserProfileService userProfileService = mock(UserProfileService.class);
    private final FilterChain chain = mock(FilterChain.class);
    private final JwtUserRequestFilter filter = new JwtUserRequestFilter(mock(UserRequestContext.class), userProfileService);

    @BeforeEach
    void setUp() {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "ES256").subject(USER.toString()).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        MDC.clear();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/broker/attachments/20000000-0000-0000-0000-000000000001", "/broker/atlassian/token"})
    void brokerCallsRecordNoProfile(String path) throws Exception {
        run(path);

        verify(userProfileService, never()).record(any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/attachments/20000000-0000-0000-0000-000000000001", "/chats/broker/attachments/1", "/broker/attachments"})
    void everyOtherPathStillDoes(String path) throws Exception {
        run(path);

        verify(userProfileService).record(eq(USER), any());
    }

    private void run(String path) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/base" + path);
        request.setContextPath("/base");
        request.setServletPath(path);

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        verify(chain).doFilter(any(), any());
    }
}
