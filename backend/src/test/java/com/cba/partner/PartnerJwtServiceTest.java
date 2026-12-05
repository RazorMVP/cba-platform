package com.cba.partner;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("PartnerJwtService — signing secret and token verification")
class PartnerJwtServiceTest {

    /** Synthetic, private-looking values; long enough for HS256 / HS512. */
    private static final String SECRET = "s".repeat(48);
    private static final String SECRET_64 = "s".repeat(64);

    private static String sign(JWSAlgorithm alg, String secret, Date expires) throws Exception {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder().subject("user-1").claim("orgId", "org-1");
        if (expires != null) claims.expirationTime(expires);
        SignedJWT jwt = new SignedJWT(new JWSHeader(alg), claims.build());
        jwt.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)));
        return jwt.serialize();
    }

    private static Date inOneHour() {
        return Date.from(Instant.now().plusSeconds(3600));
    }

    @Test
    @DisplayName("startup: a missing secret is refused outside dev mode")
    void missingSecretRefused() {
        assertThatThrownBy(() -> new PartnerJwtService("", false))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("PARTNER_JWT_SECRET");
        assertThatThrownBy(() -> PartnerJwtService.checkSecret(null, false)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("startup: every publicly known value is refused outside dev mode")
    void publicSecretsRefused() {
        for (String known : PartnerJwtService.KNOWN_PUBLIC_SECRETS) {
            assertThatThrownBy(() -> PartnerJwtService.checkSecret(known, false))
                    .as(known).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    @DisplayName("startup: a secret under 32 bytes is refused, even in dev mode")
    void shortSecretRefused() {
        assertThatThrownBy(() -> PartnerJwtService.checkSecret("s".repeat(31), false))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("32 bytes");
        assertThatThrownBy(() -> PartnerJwtService.checkSecret("s".repeat(31), true))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("startup: dev mode falls back to the dev secret and accepts known values; a private secret always passes")
    void devModeAndPrivateSecret() {
        assertThat(PartnerJwtService.checkSecret("", true)).isEqualTo(PartnerJwtService.DEV_SECRET);
        assertThat(PartnerJwtService.checkSecret("test-partner-jwt-secret-32-chars!", true))
                .isEqualTo("test-partner-jwt-secret-32-chars!");
        assertThat(PartnerJwtService.checkSecret(SECRET, false)).isEqualTo(SECRET);
    }

    @Test
    @DisplayName("verify: an HS256 token with a future expiry signed with the secret is accepted")
    void validTokenAccepted() throws Exception {
        PartnerJwtService service = new PartnerJwtService(SECRET, false);

        assertThat(service.verify(sign(JWSAlgorithm.HS256, SECRET, inOneHour())).getSubject()).isEqualTo("user-1");
    }

    @Test
    @DisplayName("verify: another key, another algorithm, no expiry or a past expiry are all refused")
    void invalidTokensRefused() throws Exception {
        PartnerJwtService service = new PartnerJwtService(SECRET_64, false);

        assertThatThrownBy(() -> service.verify(sign(JWSAlgorithm.HS256, "o".repeat(64), inOneHour())))
                .as("signed with another key").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.verify(sign(JWSAlgorithm.HS512, SECRET_64, inOneHour())))
                .as("right key, wrong algorithm").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.verify(sign(JWSAlgorithm.HS256, SECRET_64, null)))
                .as("no exp claim").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.verify(sign(JWSAlgorithm.HS256, SECRET_64, Date.from(Instant.now().minusSeconds(60)))))
                .as("expired").isInstanceOf(IllegalArgumentException.class);
    }
}
