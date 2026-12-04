package com.solesonic.security;

import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * The JWS algorithms a bearer token may be signed with. RSA is treated as broken, so the RSA families
 * ({@code RS*}, {@code PS*}) are refused outright: a token signed with an RSA key must never verify, even
 * while Keycloak still publishes an RSA key in its JWK set.
 *
 * <p>{@link NimbusJwtDecoder#withJwkSetUri(String)} accepts only RS256 when no algorithm is configured, so
 * every decoder built from a JWK set URI must go through {@link #jwkSetDecoder(String, Collection)}.
 */
public final class JwsAlgorithmPolicy {

    /** Spring Boot's own property for the resource-server algorithms, reused for the custom decoder beans. */
    public static final String PROPERTY = "spring.security.oauth2.resourceserver.jwt.jws-algorithms";
    public static final String DEFAULT = "ES256";

    private JwsAlgorithmPolicy() {
    }

    public static Set<SignatureAlgorithm> allowedAlgorithms(Collection<String> names) {
        Set<SignatureAlgorithm> allowed = new LinkedHashSet<>();

        if (names != null) {
            for (String raw : names) {
                String name = raw == null ? "" : raw.strip().toUpperCase(Locale.ROOT);

                if (name.isEmpty()) {
                    continue;
                }

                SignatureAlgorithm algorithm = SignatureAlgorithm.from(name);

                if (algorithm == null) {
                    throw new IllegalStateException("Unknown JWS algorithm '%s' in %s".formatted(name, PROPERTY));
                }

                if (name.startsWith("RS") || name.startsWith("PS")) {
                    throw new IllegalStateException("RSA JWS algorithm '%s' in %s is not allowed; use ES256, ES384 or ES512"
                            .formatted(name, PROPERTY));
                }

                allowed.add(algorithm);
            }
        }

        if (allowed.isEmpty()) {
            throw new IllegalStateException("%s must name at least one JWS algorithm".formatted(PROPERTY));
        }

        return Collections.unmodifiableSet(allowed);
    }

    public static JwtDecoder jwkSetDecoder(String jwkSetUri, Collection<String> names) {
        Set<SignatureAlgorithm> allowed = allowedAlgorithms(names);

        return NimbusJwtDecoder.withJwkSetUri(jwkSetUri)
                .jwsAlgorithms(algorithms -> {
                    algorithms.clear();
                    algorithms.addAll(allowed);
                })
                .build();
    }
}
