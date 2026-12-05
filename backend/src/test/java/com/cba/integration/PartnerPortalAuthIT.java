package com.cba.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The partner portal's own login token (HMAC, issued by {@code PartnerJwtService}) over the real
 * security chain. Until this fix every call after login was 401: Spring's resource server read the
 * same {@code Authorization: Bearer} header after {@code PartnerJwtFilter} had accepted it, tried to
 * decode it as a Keycloak RS256 token and rejected it — no test had ever sent a partner token through
 * the whole chain (the filter was only unit-tested).
 *
 * <p>The test profile keeps the dev auth bypass on, which is the hard case: the Keycloak check may be
 * skipped only for the token the partner filter verified, never because some filter (the bypass)
 * put an authentication in the context — otherwise a forged token would run as the bypass admin.
 */
@DisplayName("Partner portal token — authenticates partner calls, nothing more")
class PartnerPortalAuthIT extends AbstractIntegrationTest {

    @Autowired TestRestTemplate rest;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    private record Login(String token, String orgId) {}

    /** Registers a fresh partner organisation and logs in, as the portal does. */
    private Login registerAndLogin() throws Exception {
        String id = UUID.randomUUID().toString();
        String email = "portal-it-" + id + "@example.com";
        String password = "Portal-IT-" + id;
        ResponseEntity<String> reg = post("/api/v1/partners/register",
                Map.of("organizationName", "Portal-IT " + id, "email", email, "password", password), null);
        assertThat(reg.getStatusCode().value()).as(reg.getBody()).isEqualTo(201);

        ResponseEntity<String> login = post("/api/v1/partners/auth/login",
                Map.of("email", email, "password", password), null);
        assertThat(login.getStatusCode().value()).as(login.getBody()).isEqualTo(200);
        JsonNode data = json.readTree(login.getBody()).path("data");
        return new Login(data.path("token").asText(), data.path("user").path("organizationId").asText());
    }

    private ResponseEntity<String> post(String path, Object body, String bearer) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        if (bearer != null) h.setBearerAuth(bearer);
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, h), String.class);
    }

    private ResponseEntity<String> get(String path, String bearer) {
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(bearer);
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(h), String.class);
    }

    @Test
    @DisplayName("after login the partner reads its own usage and issues an API key (200 / 201)")
    void partnerTokenReachesOwnOrganisation() throws Exception {
        Login p = registerAndLogin();

        ResponseEntity<String> usage = get("/api/v1/partners/" + p.orgId() + "/usage", p.token());
        assertThat(usage.getStatusCode().value()).as(usage.getBody()).isEqualTo(200);

        ResponseEntity<String> key = post("/api/v1/partners/" + p.orgId() + "/api-keys",
                Map.of("name", "portal-it", "scopes", List.of("accounts_read")), p.token());
        assertThat(key.getStatusCode().value()).as(key.getBody()).isEqualTo(201);
    }

    @Test
    @DisplayName("another organisation's data is 404, not the dev-bypass admin's 200")
    void otherOrganisationIsNotFound() throws Exception {
        Login p = registerAndLogin();

        ResponseEntity<String> r = get("/api/v1/partners/" + UUID.randomUUID() + "/usage", p.token());

        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(404);
    }

    @Test
    @DisplayName("a staff-only partner action (approve) is 403 for a partner token")
    void staffActionForbidden() throws Exception {
        Login p = registerAndLogin();

        ResponseEntity<String> r = post("/api/v1/partners/" + p.orgId() + "/approve", Map.of(), p.token());

        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(403);
    }

    @Test
    @DisplayName("a tampered partner token is 401 — the bypass admin never takes its place")
    void tamperedTokenRejected() throws Exception {
        Login p = registerAndLogin();
        String t = p.token();
        // Flip the FIRST signature character: same header and claims, signature no longer valid.
        // (Not the last one: in a 32-byte HMAC's base64url the last character's low 2 bits are
        // padding, so A↔B there can decode to the same bytes and the token would still verify.)
        int s = t.lastIndexOf('.') + 1;
        String tampered = t.substring(0, s) + (t.charAt(s) == 'A' ? 'B' : 'A') + t.substring(s + 1);
        assertThat(tampered).isNotEqualTo(t);

        ResponseEntity<String> r = get("/api/v1/partners/" + p.orgId() + "/usage", tampered);

        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(401);
    }

    @Test
    @DisplayName("a suspended organisation's still-valid token authenticates nothing (401)")
    void suspendedOrganisationRejected() throws Exception {
        Login p = registerAndLogin();
        jdbc.update("UPDATE partner_organizations SET status = 'SUSPENDED' WHERE id = ?", UUID.fromString(p.orgId()));

        ResponseEntity<String> r = get("/api/v1/partners/" + p.orgId() + "/usage", p.token());

        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(401);
    }
}
