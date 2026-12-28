package com.solesonic.api.telemetry;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The host nginx's {@code auth_request} check for the browser OTLP endpoint (izzy-bot.com/otlp/,
 * pentest 2026-12-18 finding 43). nginx sends the user's access token from the {@code otlp_token}
 * cookie as a bearer token, and forwards the telemetry only if this answers 2xx. The security
 * filter chain does all the checking (signature, issuer, expiry); a request that reaches this
 * method is from a signed-in user, so there is nothing left to do.
 */
@RestController
public class TelemetryAuthorizationController {
    public static final String PATH = "/telemetry/authorize";

    @GetMapping(PATH)
    public ResponseEntity<Void> authorize() {
        return ResponseEntity.noContent().build();
    }
}
