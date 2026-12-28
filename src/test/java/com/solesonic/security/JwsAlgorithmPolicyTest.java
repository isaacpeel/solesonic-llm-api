package com.solesonic.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * RSA is treated as broken: the decoders must accept ES256 tokens and reject RSA-signed ones, even while
 * the JWK set still publishes the RSA key (the state during Keycloak's key rotation).
 */
class JwsAlgorithmPolicyTest {

    private static ECKey ecKey;
    private static RSAKey rsaKey;
    private static HttpServer jwksServer;
    private static String jwkSetUri;

    @BeforeAll
    static void startJwksServer() throws Exception {
        ecKey = new ECKeyGenerator(Curve.P_256).keyID("ec").algorithm(JWSAlgorithm.ES256).generate();
        rsaKey = new RSAKeyGenerator(2048).keyID("rsa").algorithm(JWSAlgorithm.RS256).generate();
        byte[] jwks = new JWKSet(List.<JWK>of(ecKey.toPublicJWK(), rsaKey.toPublicJWK())).toString()
                .getBytes(StandardCharsets.UTF_8);

        jwksServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        jwksServer.createContext("/certs", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, jwks.length);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write(jwks);
            }
        });
        jwksServer.start();
        jwkSetUri = "http://127.0.0.1:%d/certs".formatted(jwksServer.getAddress().getPort());
    }

    @AfterAll
    static void stopJwksServer() {
        jwksServer.stop(0);
    }

    private static String token(JWSAlgorithm algorithm, String keyId, JWSSigner signer) throws JOSEException {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject("user")
                .issueTime(new Date())
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(algorithm).keyID(keyId).build(), claims);
        jwt.sign(signer);
        return jwt.serialize();
    }

    @Test
    void defaultsAcceptAnEs256Token() throws Exception {
        JwtDecoder decoder = JwsAlgorithmPolicy.jwkSetDecoder(jwkSetUri, List.of(JwsAlgorithmPolicy.DEFAULT));

        Jwt jwt = decoder.decode(token(JWSAlgorithm.ES256, "ec", new ECDSASigner(ecKey)));

        assertThat(jwt.getSubject()).isEqualTo("user");
    }

    @Test
    void rejectsAnRsaSignedTokenEvenWhenTheRsaKeyIsPublished() throws Exception {
        JwtDecoder decoder = JwsAlgorithmPolicy.jwkSetDecoder(jwkSetUri, List.of(JwsAlgorithmPolicy.DEFAULT));

        for (JWSAlgorithm rsa : List.of(JWSAlgorithm.RS256, JWSAlgorithm.PS256)) {
            String token = token(rsa, "rsa", new RSASSASigner(rsaKey));
            assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
        }
    }

    @Test
    void parsesAConfiguredListInOrder() {
        assertThat(JwsAlgorithmPolicy.allowedAlgorithms(List.of(" es256 ", "ES384", "")))
                .containsExactly(SignatureAlgorithm.ES256, SignatureAlgorithm.ES384);
    }

    @Test
    void refusesRsaAlgorithmsInConfiguration() {
        for (String rsa : Arrays.asList("RS256", "rs512", "PS256")) {
            assertThatThrownBy(() -> JwsAlgorithmPolicy.allowedAlgorithms(List.of("ES256", rsa)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("not allowed");
        }
    }

    @Test
    void refusesUnknownOrEmptyConfiguration() {
        assertThatThrownBy(() -> JwsAlgorithmPolicy.allowedAlgorithms(List.of("EdDSA")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Unknown");
        assertThatThrownBy(() -> JwsAlgorithmPolicy.allowedAlgorithms(List.of(" ")))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> JwsAlgorithmPolicy.allowedAlgorithms(null))
                .isInstanceOf(IllegalStateException.class);
    }
}
