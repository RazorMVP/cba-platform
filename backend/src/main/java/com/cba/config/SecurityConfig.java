package com.cba.config;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer.FrameOptionsConfig;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Collection;
import java.util.List;
import java.util.Map;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    /** Injected only when app.auth-bypass=true (dev mode). Absent in production. */
    @Autowired(required = false)
    private DevAuthBypassFilter devAuthBypassFilter;

    /** Rate limit filter — runs after every authentication filter, keyed on the verified caller. */
    @Autowired
    private RateLimitFilter rateLimitFilter;

    /** Partner JWT filter — validates HMAC partner tokens for /api/v1/partners/** */
    @Autowired
    private com.cba.partner.PartnerJwtFilter partnerJwtFilter;

    /** Partner API-key filter — authenticates machine-to-machine "Authorization: ApiKey ..." requests */
    @Autowired
    private com.cba.partner.PartnerApiKeyAuthFilter partnerApiKeyAuthFilter;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        // Rate limiting runs after authentication (just before authorization), so its bucket and
        // tier come from the verified login. Before, it ran first and trusted an X-Rate-Tier header
        // and unverified token claims (backlog 16). Anonymous callers are still limited, per IP.
        http.addFilterBefore(rateLimitFilter, AuthorizationFilter.class);
        // Partner JWT filter runs before Keycloak JWT processing
        http.addFilterBefore(partnerJwtFilter, UsernamePasswordAuthenticationFilter.class);
        // Partner API-key (M2M) filter — authenticates "Authorization: ApiKey ..." requests
        http.addFilterBefore(partnerApiKeyAuthFilter, UsernamePasswordAuthenticationFilter.class);

        if (devAuthBypassFilter != null) {
            http.addFilterBefore(devAuthBypassFilter, UsernamePasswordAuthenticationFilter.class);
        }

        http
            .csrf(AbstractHttpConfigurer::disable)
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                // CORS preflight — must be permitted before any auth check
                .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()

                // Partner portal public endpoints
                .requestMatchers(
                    "/api/v1/partners/register",
                    "/api/v1/partners/auth/login"
                ).permitAll()

                // Partner — bank-staff operations (Keycloak ADMIN only; namespaced partner
                // roles cannot match ROLE_ADMIN, so a partner admin cannot self-approve)
                .requestMatchers(HttpMethod.GET, "/api/v1/partners").hasRole("ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/v1/partners/usage").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/v1/partners/*/approve").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/v1/partners/*/reject").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/v1/partners/*/suspend").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/v1/partners/*/reactivate").hasRole("ADMIN")

                // Partner — developer self-service (partner JWT or API key; ADMIN = staff/dev-bypass override)
                .requestMatchers("/api/v1/partners/**")
                    .hasAnyRole("PARTNER_DEVELOPER", "PARTNER_ADMIN", "ADMIN")

                // Public endpoints — health, docs
                .requestMatchers(
                    "/actuator/health",
                    "/actuator/health/**",
                    "/actuator/info",
                    "/api-docs",
                    "/api-docs.yaml",
                    "/api-docs/**",
                    "/swagger-ui/**",
                    "/swagger-ui.html",
                    "/v3/api-docs/**"
                ).permitAll()

                // Open Banking — customer + TPP access
                .requestMatchers("/open-banking/**")
                    .hasAnyRole("CUSTOMER", "API_CLIENT")

                // Admin-only operations — before the per-method rules, which would match first
                .requestMatchers("/api/v1/admin/**")
                    .hasRole("ADMIN")

                // card-service's debit-card balance check (service role CARD_SERVICE) — before the
                // GET catch-all, which doesn't admit service roles
                .requestMatchers(HttpMethod.GET, "/api/v1/accounts/*/balance")
                    .hasAnyRole("CARD_SERVICE", "ADMIN", "TELLER")
                // card-service reserves, clears, debits and releases card funds — before the POST catch-all
                .requestMatchers(HttpMethod.POST, "/api/v1/accounts/*/card-holds", "/api/v1/accounts/*/card-holds/*/release",
                        "/api/v1/accounts/*/card-holds/*/capture", "/api/v1/accounts/*/card-debits")
                    .hasAnyRole("CARD_SERVICE", "ADMIN")
                // The external payments gateway's settlement callback (backlog 1): no user token — the
                // controller verifies the gateway's HMAC signature (EXTERNAL_PAYMENT_CALLBACK_SECRET; unset → 503).
                .requestMatchers(HttpMethod.POST, "/api/v1/payments/external/callbacks")
                    .permitAll()
                // card-service posts a card scheme's net settlement (backlog 15b) — before the POST catch-all.
                // Service role only: it reconciles the scheme report first; no person posts to 2300/1003 here.
                .requestMatchers(HttpMethod.POST, "/api/v1/card-settlements")
                    .hasRole("CARD_SERVICE")
                // card-service posts prepaid wallet loads, unloads, clearing and refunds (backlog 15c) — service role only
                .requestMatchers(HttpMethod.POST, "/api/v1/card-prepaid/**")
                    .hasRole("CARD_SERVICE")

                // Read-only access for all authenticated roles
                .requestMatchers(HttpMethod.GET, "/api/v1/**")
                    .hasAnyRole("ADMIN", "TELLER", "CUSTOMER")

                // Write operations require ADMIN or TELLER
                .requestMatchers(HttpMethod.POST, "/api/v1/**")
                    .hasAnyRole("ADMIN", "TELLER")
                .requestMatchers(HttpMethod.PUT, "/api/v1/**")
                    .hasAnyRole("ADMIN", "TELLER")
                .requestMatchers(HttpMethod.PATCH, "/api/v1/**")
                    .hasAnyRole("ADMIN", "TELLER")
                // DELETE had no rule and fell through to "any authenticated caller" (partner and
                // API-client tokens included). Customers may delete only what @PreAuthorize lets
                // them own (a beneficiary, their push device).
                .requestMatchers(HttpMethod.DELETE, "/api/v1/**")
                    .hasAnyRole("ADMIN", "TELLER", "CUSTOMER")

                .anyRequest().authenticated()
            )
            .oauth2ResourceServer(oauth2 -> oauth2
                .bearerTokenResolver(partnerAwareBearerTokenResolver())
                .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
            )
            .headers(headers -> headers
                .frameOptions(FrameOptionsConfig::deny)
                // X-XSS-Protection header removed in Spring Security 6.1 — handled by CSP below
                .contentSecurityPolicy(csp ->
                    csp.policyDirectives("default-src 'self'; frame-ancestors 'none'")
                )
            );

        return http.build();
    }

    /**
     * The Keycloak resource server reads every {@code Authorization: Bearer} header, including the
     * partner portal's own HMAC token that {@code PartnerJwtFilter} (earlier in the chain) has
     * already verified — and rejects it as "not a Keycloak token", so every partner call after login
     * was 401. This resolver hands the resource server no token when the header carries exactly the
     * token the partner filter verified and authenticated (its request attribute).
     *
     * <p>The skip rests on that verification, never on what the token says about itself (its
     * {@code alg}) and never on "something is already authenticated": under the dev auth bypass
     * every request is, and a forged token would then run as the bypass admin. A forged, expired or
     * suspended-organisation token never gets the attribute, so the resource server still rejects it.
     */
    static BearerTokenResolver partnerAwareBearerTokenResolver() {
        DefaultBearerTokenResolver keycloak = new DefaultBearerTokenResolver();
        return request -> {
            String token = keycloak.resolve(request);
            Object verifiedPartnerToken =
                    request.getAttribute(com.cba.partner.PartnerJwtFilter.VERIFIED_TOKEN_ATTRIBUTE);
            return token != null && token.equals(verifiedPartnerToken) ? null : token;
        };
    }

    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtAuthenticationConverter jwtConverter = new JwtAuthenticationConverter();
        jwtConverter.setJwtGrantedAuthoritiesConverter(SecurityConfig::realmRoles);
        return jwtConverter;
    }

    /**
     * Keycloak puts realm roles in the nested claim {@code realm_access.roles}.
     * {@code JwtGrantedAuthoritiesConverter.setAuthoritiesClaimName} takes a top-level claim
     * name only, so "realm_access.roles" there matched nothing and real tokens carried no
     * roles; read the nested list instead. Each role becomes {@code ROLE_<role>}.
     */
    static Collection<GrantedAuthority> realmRoles(Jwt jwt) {
        Map<String, Object> realmAccess = jwt.getClaimAsMap("realm_access");
        if (realmAccess == null || !(realmAccess.get("roles") instanceof Collection<?> roles)) {
            return List.of();
        }
        return roles.stream()
                .map(role -> (GrantedAuthority) new SimpleGrantedAuthority("ROLE_" + role))
                .toList();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOriginPatterns(List.of(
            "http://localhost:4200",    // Angular dev server (legacy)
            "http://localhost:3000",    // Partner portal dev server (Vite)
            "http://localhost:5173",    // React dev server (Vite)
            "https://*.cba.com",       // Production domains
            "https://*.vercel.app"     // Vercel preview deployments
        ));
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of(
            "Authorization", "Content-Type", "Accept",
            "X-Requested-With", "X-FAPI-Interaction-ID", "X-FAPI-Auth-Date"
        ));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}
