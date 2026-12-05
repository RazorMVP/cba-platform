package com.cba.partner;

import com.nimbusds.jwt.JWTClaimsSet;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class PartnerJwtFilter extends OncePerRequestFilter {

    /**
     * Request attribute holding the exact bearer token this filter verified and authenticated.
     * {@code SecurityConfig.partnerAwareBearerTokenResolver} reads it so Spring's Keycloak resource
     * server leaves that token alone — without it the resource server decodes the HMAC partner token
     * as a Keycloak RS256 token and answers 401 on every partner call after login.
     */
    public static final String VERIFIED_TOKEN_ATTRIBUTE = PartnerJwtFilter.class.getName() + ".VERIFIED_TOKEN";

    private final PartnerJwtService jwtService;
    private final PartnerOrganizationRepository orgRepository;

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String path = request.getRequestURI();
        if (!path.startsWith("/api/v1/partners")) {
            chain.doFilter(request, response);
            return;
        }

        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            chain.doFilter(request, response);
            return;
        }

        String token = header.substring(7);
        try {
            JWTClaimsSet claims = jwtService.verify(token);
            if (organisationActive(claims)) {
                String role = (String) claims.getClaim("role");
                if (role == null || role.isBlank()) role = "DEVELOPER";
                // Partner roles are namespaced (ROLE_PARTNER_*) so a partner ADMIN can never
                // collide with the Keycloak staff ROLE_ADMIN used to gate bank-staff endpoints.
                var auth = new UsernamePasswordAuthenticationToken(
                        claims.getSubject(),
                        null,
                        List.of(new SimpleGrantedAuthority("ROLE_PARTNER_" + role))
                );
                auth.setDetails(claims);
                SecurityContextHolder.getContext().setAuthentication(auth);
                // Only a verified token of an active organisation: a forged, expired or suspended
                // one never sets it, so the Keycloak check still runs on it and rejects it.
                request.setAttribute(VERIFIED_TOKEN_ATTRIBUTE, token);
            }
        } catch (Exception ignored) {
            // invalid partner token — let the chain continue; endpoint will reject if auth required
        }

        chain.doFilter(request, response);
    }

    /**
     * The organisation as it is now, by the verified {@code orgId} claim — never the token's own
     * {@code status} claim, which can be up to 24 h old. A suspended (or deleted) organisation's
     * tokens authenticate nothing.
     */
    private boolean organisationActive(JWTClaimsSet claims) {
        Object orgId = claims.getClaim("orgId");
        if (orgId == null) {
            return false;
        }
        return orgRepository.findById(UUID.fromString(orgId.toString()))
                .map(org -> !org.isSuspended())
                .orElse(false);
    }
}
