package com.solesonic.mcp.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;

/**
 * Keeps the connection to the MCP server through its restarts. The MCP client opens a new session by itself, but only after
 * one call has failed on the old one, and calls that were under way when the server went only fail then too. Listing the
 * tools every few seconds makes that call nobody's, and picks up the tools of a new version.
 */
@Component
public class McpConnectionKeeper {
    private static final Logger log = LoggerFactory.getLogger(McpConnectionKeeper.class);

    private static final Duration LIMIT = Duration.ofSeconds(8);

    private final McpIdentityProvider mcpIdentityProvider;
    private final Duration limit;
    private boolean connected = true;

    @Autowired
    public McpConnectionKeeper(McpIdentityProvider mcpIdentityProvider) {
        this(mcpIdentityProvider, LIMIT);
    }

    McpConnectionKeeper(McpIdentityProvider mcpIdentityProvider, Duration limit) {
        this.mcpIdentityProvider = mcpIdentityProvider;
        this.limit = limit;
    }

    @Scheduled(fixedDelayString = "${solesonic.mcp.heartbeat-interval}")
    public void check() {
        try {
            refresh();
        } catch (RuntimeException lost) {
            if (connected) {
                log.warn("Lost the connection to the MCP server: {}", lost.toString());
                connected = false;
            }

            try {
                //On a restarted server the first call only ends the old session. This one opens the new one.
                refresh();
            } catch (RuntimeException stillAway) {
                log.debug("The MCP server doesn't answer: {}", stillAway.toString());
                return;
            }
        }

        if (!connected) {
            log.info("Connected to the MCP server again");
            connected = true;
        }
    }

    private void refresh() {
        Mono.fromRunnable(mcpIdentityProvider::refresh)
                .subscribeOn(Schedulers.boundedElastic())
                .block(limit);
    }
}
