package com.solesonic.exception.a2a;

/**
 * A turn refused because the user's identity could not be carried to the agent (agentic identity, enforce
 * mode): the user has no access to the agent, or Keycloak would not issue a token for it. The message reaches
 * the client verbatim, so it names only the agent.
 */
public class A2AAgentAccessException extends RuntimeException {

    private A2AAgentAccessException(String message) {
        super(message);
    }

    public static A2AAgentAccessException noAccess(String agentName) {
        return new A2AAgentAccessException("You don't have access to the %s agent.".formatted(agentName));
    }

    public static A2AAgentAccessException noIdentity(String agentName) {
        return new A2AAgentAccessException(
                "Your sign-in couldn't be passed to the %s agent. Reload the page and send your message again."
                        .formatted(agentName));
    }
}
