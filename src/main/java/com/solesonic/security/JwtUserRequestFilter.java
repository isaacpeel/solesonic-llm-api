package com.solesonic.security;

import com.solesonic.api.chat.BrokerAttachmentController;
import com.solesonic.api.agentupdate.AgentUpdateController;
import com.solesonic.config.logging.MdcRequestFilter;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.user.UserProfileService;
import jakarta.annotation.Nonnull;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

import static com.solesonic.security.SecurityConfig.BROKER_ATLASSIAN_TOKEN;

@Component
@Order(1)
@Profile({"prod", "prod-nginx"})
public class JwtUserRequestFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(JwtUserRequestFilter.class);

    public static final String SUB = "sub";
    private final UserRequestContext userRequestContext;
    private final UserProfileService userProfileService;

    public JwtUserRequestFilter(UserRequestContext userRequestContext, UserProfileService userProfileService) {
        this.userRequestContext = userRequestContext;
        this.userProfileService = userProfileService;
    }

    @Override
    protected void doFilterInternal(@Nonnull HttpServletRequest request,
                                    @Nonnull HttpServletResponse response,
                                    @Nonnull FilterChain filterChain) throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

        String requestPath = request.getRequestURI();

        if(requestPath.endsWith(BROKER_ATLASSIAN_TOKEN)) {
            filterChain.doFilter(request, response);
            return;
        }

        //An agent's service client, not a user: its subject is a Keycloak service account, which
        //must not be recorded as a user profile. The chain still requires a valid token, and the
        //endpoint its role.
        if (requestPath.endsWith(AgentUpdateController.PATH)) {
            filterChain.doFilter(request, response);
            return;
        }

        //The user's token as the MCP server exchanged it: it carries no profile claims to record. The endpoint
        //requires that token, and reads the user from it. Matched from the start of the servlet path, so that no
        //other endpoint can be reached past this filter.
        if (request.getServletPath().startsWith(BrokerAttachmentController.PATH + "/")) {
            filterChain.doFilter(request, response);
            return;
        }

        log.debug("Checking for user to log");

        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
            String userId = jwt.getClaimAsString(SUB);

            if (userId != null) {
                UUID parsedUserId = UUID.fromString(userId);
                userRequestContext.setUserId(parsedUserId);
                MDC.put(MdcRequestFilter.USER_ID, userId);
                userProfileService.record(parsedUserId, jwt);
            }
        } else {
            //If there is no authentication, always throw an exception. An AuthenticationException
            //rather than an IllegalStateException so that ExceptionTranslationFilter — which this
            //filter now sits downstream of — answers with the entry point's 401 and its
            //authn.failure event, instead of letting a 500 escape the chain unlogged.
            throw new InsufficientAuthenticationException("Anonymous authentication is not allowed.");
        }

        filterChain.doFilter(request, response);
    }
}
