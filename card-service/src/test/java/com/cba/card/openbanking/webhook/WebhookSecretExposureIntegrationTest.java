package com.cba.card.openbanking.webhook;

import com.cba.card.integration.AbstractCardIntegrationTest;
import com.cba.card.openbanking.apikey.ApiKeyService;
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
 * A webhook's signing secret is shown once, in the answer to its registration, and never again. Each API key
 * sees, deletes and reads the deliveries of its own webhooks only; a staff ADMIN sees them all.
 *
 * <p>Until wave 3c PR 0 {@code Webhook.secret} was serialised in {@code GET /card-api/v1/webhooks} and in each
 * delivery's nested webhook, and the list returned every key's webhooks: any API key could read another
 * integration's HMAC secret (and forge deliveries to its endpoint) or delete its webhook.
 */
@DisplayName("Webhook secrets are shown once; webhooks belong to the API key that registered them")
class WebhookSecretExposureIntegrationTest extends AbstractCardIntegrationTest {

    @Autowired TestRestTemplate rest;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    @Test
    @DisplayName("the secret appears in the registration answer only — not in the list, the webhook or a delivery")
    void secretShownOnce() throws Exception {
        String keyA = apiKey("wh-a");

        JsonNode reg = register(keyA, "partner A hook");
        String secret = reg.path("secret").asText();
        String id = reg.path("webhook").path("id").asText();
        assertThat(secret).as("returned once at registration").hasSizeGreaterThan(30);
        assertThat(reg.path("webhook").has("secret")).as("not inside the webhook object").isFalse();
        assertThat(jdbc.queryForObject("SELECT secret_hash FROM webhooks WHERE id = ?::uuid", String.class, id))
                .as("still stored, it signs every delivery").isEqualTo(secret);

        insertDelivery(id);
        for (ResponseEntity<String> r : List.of(
                call(HttpMethod.GET, "/card-api/v1/webhooks", apiKeyHeaders(keyA)),
                call(HttpMethod.GET, "/card-api/v1/webhooks", admin()),
                call(HttpMethod.GET, "/card-api/v1/webhooks/" + id + "/deliveries", apiKeyHeaders(keyA)),
                call(HttpMethod.GET, "/card-api/v1/webhooks/" + id + "/deliveries", admin()))) {
            assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
            assertThat(r.getBody()).doesNotContain(secret).doesNotContain("\"secret\"");
        }
        JsonNode delivery = data(call(HttpMethod.GET, "/card-api/v1/webhooks/" + id + "/deliveries",
                apiKeyHeaders(keyA))).get(0);
        assertThat(delivery.path("webhookId").asText()).isEqualTo(id);
        assertThat(delivery.has("webhook")).as("no nested webhook").isFalse();
    }

    @Test
    @DisplayName("another API key can't see, delete or read the deliveries of a webhook it didn't register")
    void ownedByItsKey() throws Exception {
        String keyA = apiKey("wh-owner");
        String keyB = apiKey("wh-other");
        String id = register(keyA, "owned hook").path("webhook").path("id").asText();
        insertDelivery(id);

        assertThat(ids(call(HttpMethod.GET, "/card-api/v1/webhooks", apiKeyHeaders(keyA)))).contains(id);
        assertThat(ids(call(HttpMethod.GET, "/card-api/v1/webhooks", apiKeyHeaders(keyB)))).doesNotContain(id);
        assertThat(ids(call(HttpMethod.GET, "/card-api/v1/webhooks", admin()))).as("staff see all").contains(id);

        ResponseEntity<String> deliveries =
                call(HttpMethod.GET, "/card-api/v1/webhooks/" + id + "/deliveries", apiKeyHeaders(keyB));
        assertThat(deliveries.getStatusCode().value()).as(deliveries.getBody()).isEqualTo(404);
        assertThat(deliveries.getBody()).contains("WEBHOOK_NOT_FOUND");

        ResponseEntity<String> delete = call(HttpMethod.DELETE, "/card-api/v1/webhooks/" + id, apiKeyHeaders(keyB));
        assertThat(delete.getStatusCode().value()).as(delete.getBody()).isEqualTo(404);
        assertThat(jdbc.queryForObject("SELECT active FROM webhooks WHERE id = ?::uuid", Boolean.class, id))
                .as("still active").isTrue();

        ResponseEntity<String> own = call(HttpMethod.DELETE, "/card-api/v1/webhooks/" + id, apiKeyHeaders(keyA));
        assertThat(own.getStatusCode().value()).as(own.getBody()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT active FROM webhooks WHERE id = ?::uuid", Boolean.class, id)).isFalse();
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private String apiKey(String name) {
        String raw = "cba_whit_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.update("INSERT INTO api_keys (name, key_hash, created_by, tier) VALUES (?, ?, ?, ?)",
                name, ApiKeyService.sha256hex(raw), UUID.randomUUID(), "BASIC");
        return raw;
    }

    private JsonNode register(String key, String name) throws Exception {
        HttpHeaders h = apiKeyHeaders(key);
        h.setContentType(MediaType.APPLICATION_JSON);
        Map<String, Object> body = Map.of(
                "name", name, "callbackUrl", "https://hooks.example.test/" + UUID.randomUUID(),
                "events", List.of("CARD.ISSUED"));
        ResponseEntity<String> r = rest.exchange("/card-api/v1/webhooks", HttpMethod.POST,
                new HttpEntity<>(json.writeValueAsString(body), h), String.class);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(201);
        return json.readTree(r.getBody()).path("data");
    }

    /** A delivery row written directly: publishing an event would also try to reach the callback URL. */
    private void insertDelivery(String webhookId) {
        jdbc.update("INSERT INTO webhook_delivery_log (webhook_id, event_type, delivery_uuid, payload, status) "
                + "VALUES (?::uuid, 'CARD.ISSUED', ?, '{}'::jsonb, 'FAILED')", webhookId, UUID.randomUUID().toString());
    }

    private List<String> ids(ResponseEntity<String> r) throws Exception {
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
        return data(r).findValuesAsText("id");
    }

    private JsonNode data(ResponseEntity<String> r) throws Exception {
        return json.readTree(r.getBody()).path("data");
    }

    private ResponseEntity<String> call(HttpMethod method, String path, HttpHeaders headers) {
        return rest.exchange(path, method, new HttpEntity<>(headers), String.class);
    }

    private static HttpHeaders apiKeyHeaders(String raw) {
        HttpHeaders h = new HttpHeaders();
        h.set(HttpHeaders.AUTHORIZATION, "ApiKey " + raw);
        return h;
    }

    private static HttpHeaders admin() {
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(ROLES_TOKEN + ".ADMIN");
        return h;
    }
}
