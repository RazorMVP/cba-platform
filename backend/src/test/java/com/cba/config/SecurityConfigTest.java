package com.cba.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("SecurityConfig — Keycloak realm roles")
class SecurityConfigTest {

    @Test
    @DisplayName("realm_access.roles (nested, as Keycloak issues it) become ROLE_ authorities")
    void realmRoles_nestedClaim() {
        Jwt jwt = jwt(Map.of("realm_access", Map.of("roles", List.of("CUSTOMER", "offline_access"))));

        assertThat(SecurityConfig.realmRoles(jwt)).extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_CUSTOMER", "ROLE_offline_access");
    }

    @Test
    @DisplayName("no realm_access claim, or no roles in it: no authorities")
    void realmRoles_missing() {
        assertThat(SecurityConfig.realmRoles(jwt(Map.of("scope", "openid")))).isEmpty();
        assertThat(SecurityConfig.realmRoles(jwt(Map.of("realm_access", Map.of())))).isEmpty();
    }

    @Test
    @DisplayName("bearer resolver: skips only the exact token PartnerJwtFilter verified")
    void partnerAwareBearerTokenResolver() {
        var resolver = SecurityConfig.partnerAwareBearerTokenResolver();

        var keycloakCall = new org.springframework.mock.web.MockHttpServletRequest();
        keycloakCall.addHeader("Authorization", "Bearer kc-token");
        assertThat(resolver.resolve(keycloakCall)).as("no partner verification: Keycloak checks it").isEqualTo("kc-token");

        var verifiedPartner = new org.springframework.mock.web.MockHttpServletRequest();
        verifiedPartner.addHeader("Authorization", "Bearer partner-token");
        verifiedPartner.setAttribute(com.cba.partner.PartnerJwtFilter.VERIFIED_TOKEN_ATTRIBUTE, "partner-token");
        assertThat(resolver.resolve(verifiedPartner)).as("verified partner token: Keycloak leaves it").isNull();

        var otherToken = new org.springframework.mock.web.MockHttpServletRequest();
        otherToken.addHeader("Authorization", "Bearer something-else");
        otherToken.setAttribute(com.cba.partner.PartnerJwtFilter.VERIFIED_TOKEN_ATTRIBUTE, "partner-token");
        assertThat(resolver.resolve(otherToken)).as("a different token is still checked").isEqualTo("something-else");

        assertThat(resolver.resolve(new org.springframework.mock.web.MockHttpServletRequest())).isNull();
    }

    @Test
    @DisplayName("the converter bean maps the token's realm roles")
    void converterBean() {
        var converter = new SecurityConfig().jwtAuthenticationConverter();
        var auth = converter.convert(jwt(Map.of("realm_access", Map.of("roles", List.of("TELLER")))));

        assertThat(auth.getAuthorities()).extracting(GrantedAuthority::getAuthority).containsExactly("ROLE_TELLER");
    }

    private static Jwt jwt(Map<String, Object> claims) {
        Jwt.Builder b = Jwt.withTokenValue("token").header("alg", "none").subject("kc-user");
        claims.forEach(b::claim);
        return b.build();
    }
}
