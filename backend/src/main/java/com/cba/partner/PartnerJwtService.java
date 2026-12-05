package com.cba.partner;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.Set;

/**
 * {@code final}: the constructor refuses a bad signing secret by throwing, and a class whose constructor
 * throws must not be subclassable — a subclass could override {@code finalize()} and revive the half-built
 * object (finalizer attack, SpotBugs CT_CONSTRUCTOR_THROW). Nothing proxies it (no AOP annotations), and
 * Mockito's inline mock maker mocks final classes.
 */
@Service
public final class PartnerJwtService {

    /** HS256 needs a key of at least 256 bits (RFC 7518 §3.2). */
    static final int MIN_SECRET_BYTES = 32;

    /** Used only when dev mode allows it and no secret is configured. Public: it is in this repository. */
    static final String DEV_SECRET = "partner-dev-secret-key-change-in-production-minimum-256-bits";

    /** Values anyone can read in this (public) repository or its deployment templates. */
    static final Set<String> KNOWN_PUBLIC_SECRETS = Set.of(
            DEV_SECRET,
            "test-partner-jwt-secret-32-chars!",
            "<CHANGE_ME_MIN_32_CHARS>",
            "<CHANGE_ME>");

    private final byte[] secret;

    public PartnerJwtService(@Value("${app.partner.jwt-secret:}") String secret,
                             @Value("${app.partner.allow-dev-jwt-secret:false}") boolean allowDevSecret) {
        this.secret = checkSecret(secret, allowDevSecret).getBytes(StandardCharsets.UTF_8);
    }

    /**
     * The secret signs every partner portal login token; anyone who knows it can mint a token for any
     * organisation and role. So the backend refuses to start with a missing, short or publicly known
     * secret — until cont. 73 every environment but the test profile signed with {@link #DEV_SECRET},
     * which is committed in this public repository. Dev mode ({@code app.partner.allow-dev-jwt-secret},
     * set only in the dev / docker / test profiles) accepts the public values for local runs.
     */
    static String checkSecret(String secret, boolean allowDevSecret) {
        if (secret == null || secret.isBlank()) {
            if (allowDevSecret) {
                return DEV_SECRET;
            }
            throw new IllegalStateException("backend: app.partner.jwt-secret (PARTNER_JWT_SECRET) is not set. "
                    + "It signs partner portal tokens; generate one with: openssl rand -base64 48");
        }
        if (KNOWN_PUBLIC_SECRETS.contains(secret) && !allowDevSecret) {
            throw new IllegalStateException("backend: the partner JWT secret is a public default or placeholder. "
                    + "Set PARTNER_JWT_SECRET to a private value (openssl rand -base64 48).");
        }
        if (secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("backend: the partner JWT secret is shorter than "
                    + MIN_SECRET_BYTES + " bytes; HS256 needs at least 256 bits.");
        }
        return secret;
    }

    public String generateToken(PartnerUser user) {
        try {
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .subject(user.getId().toString())
                    .claim("email", user.getEmail())
                    .claim("role", user.getRole())
                    .claim("orgId", user.getOrganization().getId().toString())
                    .claim("orgName", user.getOrganization().getName())
                    .claim("status", user.getOrganization().getStatus().name())
                    .claim("tier", user.getOrganization().getTier())
                    .claim("environment", user.getOrganization().getEnvironment().name())
                    .issueTime(Date.from(Instant.now()))
                    .expirationTime(Date.from(Instant.now().plusSeconds(86400)))
                    .build();
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
            jwt.sign(new MACSigner(secret));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException("JWT signing failed", e);
        }
    }

    public JWTClaimsSet verify(String token) {
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            // Only what generateToken issues: HS256. Checked before verifying, not left to MACVerifier.
            if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm())) {
                throw new IllegalArgumentException("Unexpected algorithm");
            }
            if (!jwt.verify(new MACVerifier(secret))) throw new IllegalArgumentException("Invalid signature");
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            Date expires = claims.getExpirationTime();
            if (expires == null) throw new IllegalArgumentException("Token has no expiry");
            if (expires.before(Date.from(Instant.now()))) throw new IllegalArgumentException("Token expired");
            return claims;
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid partner token", e);
        }
    }
}
