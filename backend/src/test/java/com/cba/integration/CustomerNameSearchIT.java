package com.cba.integration;

import com.cba.customer.CustomerNameIndexRebuilder;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Customer name search through the blind index, over HTTP and PostgreSQL (plan
 * 2026-12-16-customer-name-blind-index). Names are encrypted with a random IV, so until this the
 * Customers list and the global search could only match the customer number.
 *
 * <p>The database is shared with other suites, so every name carries a random letter tag and results
 * are asserted exactly for searches that include it.
 */
@DisplayName("Customer name search — blind index")
class CustomerNameSearchIT extends AbstractIntegrationTest {

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired CustomerNameIndexRebuilder rebuilder;

    String tagA, tagB;
    UUID ada, li;

    @BeforeEach
    void data() throws Exception {
        tagA = letters(8);
        tagB = letters(8);
        ada = create("Adébáyọ̀", "Ogun" + tagA);
        li = create("Li", "Wei" + tagB);
    }

    private static String letters(int n) {
        SecureRandom r = new SecureRandom();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) {
            b.append((char) ('a' + r.nextInt(26)));
        }
        return b.toString();
    }

    private UUID create(String first, String last) throws Exception {
        ResponseEntity<String> r = rest.postForEntity("/api/v1/customers", Map.of(
                "firstName", first, "lastName", last,
                "email", letters(10) + "@example.com"), String.class);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(201);
        return UUID.fromString(json.readTree(r.getBody()).get("data").get("id").asText());
    }

    private JsonNode list(String query) throws Exception {
        ResponseEntity<String> r = rest.getForEntity("/api/v1/customers?size=1000&" + query, String.class);
        assertThat(r.getStatusCode().value()).as(query + " → " + r.getBody()).isEqualTo(200);
        return json.readTree(r.getBody()).get("data");
    }

    private List<String> ids(String query) throws Exception {
        List<String> out = new ArrayList<>();
        list(query).get("content").forEach(n -> out.add(n.get("id").asText()));
        return out;
    }

    private String[] storedIndex(UUID id) {
        return jdbc.queryForObject("SELECT name_index FROM customers WHERE id = ?",
                (rs, i) -> (String[]) rs.getArray(1).getArray(), id);
    }

    // ── what matches ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("whole names, 3+-letter prefixes, any case, accent-free spelling; every word must match")
    void matches() throws Exception {
        String last = "ogun" + tagA;
        assertThat(ids("search=" + last)).containsExactly(ada.toString());
        assertThat(ids("search=ADEBAYO+" + last)).containsExactly(ada.toString());
        assertThat(ids("search=ade+" + last.substring(0, 7))).containsExactly(ada.toString());
        assertThat(ids("search=adebayx+" + last)).isEmpty();
        assertThat(ids("search=bayo+" + last)).isEmpty();          // prefixes, not substrings
    }

    @Test
    @DisplayName("a word under 3 letters must be a whole name word")
    void shortWords() throws Exception {
        assertThat(ids("search=li+wei" + tagB)).containsExactly(li.toString());
        assertThat(ids("search=l+wei" + tagB)).isEmpty();
    }

    @Test
    @DisplayName("with a KYC filter; the page total counts only matches")
    void withKycStatus() throws Exception {
        assertThat(ids("kycStatus=PENDING_KYC&search=ogun" + tagA)).containsExactly(ada.toString());
        assertThat(ids("kycStatus=ACTIVE&search=ogun" + tagA)).isEmpty();
        assertThat(list("search=ogun" + tagA).get("totalElements").asLong()).isEqualTo(1);
    }

    @Test
    @DisplayName("the customer number still matches, and % is literal")
    void numberAndWildcard() throws Exception {
        String number = json.readTree(rest.getForEntity("/api/v1/customers/" + ada, String.class).getBody())
                .get("data").get("externalId").asText();
        assertThat(ids("search=" + number)).containsExactly(ada.toString());
        assertThat(ids("search=%25")).isEmpty();
    }

    // ── keeping the index current ────────────────────────────────────────────

    @Test
    @DisplayName("a profile update moves the index: the old name no longer matches, the new one does")
    void profileUpdate() throws Exception {
        String renamed = "Okafor" + letters(8);
        ResponseEntity<String> r = rest.exchange("/api/v1/customers/" + ada, HttpMethod.PUT,
                new HttpEntity<>(Map.of("lastName", renamed)), String.class);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);

        assertThat(ids("search=ogun" + tagA)).isEmpty();
        assertThat(ids("search=" + renamed.toLowerCase())).containsExactly(ada.toString());
    }

    @Test
    @DisplayName("a change that isn't the name keeps the stored index as it is")
    void otherChangeKeepsIndex() throws Exception {
        String[] before = storedIndex(ada);
        ResponseEntity<String> r = rest.postForEntity("/api/v1/customers/" + ada + "?command=activate", null, String.class);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);

        assertThat(storedIndex(ada)).containsExactly(before);
        assertThat(ids("kycStatus=ACTIVE&search=ogun" + tagA)).containsExactly(ada.toString());
    }

    @Test
    @DisplayName("the database holds no readable name: 64 opaque values")
    void nothingReadable() {
        String[] stored = storedIndex(ada);
        assertThat(stored).hasSize(64);
        assertThat(String.join(" ", stored).toLowerCase()).doesNotContain("adebayo", tagA);
    }

    // ── global search ────────────────────────────────────────────────────────

    @Test
    @DisplayName("GET /search finds a client by name and returns the name")
    void globalSearch() throws Exception {
        ResponseEntity<String> r = rest.getForEntity(
                "/api/v1/search?query=ade+ogun" + tagA + "&resource=CLIENTS", String.class);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
        JsonNode hits = json.readTree(r.getBody()).get("data");
        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).get("entityId").asText()).isEqualTo(ada.toString());
        assertThat(hits.get(0).get("entityName").asText()).isEqualTo("Adébáyọ̀ Ogun" + tagA);
    }

    // ── rebuild ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("startup fill: a row without an index is indexed, and the customer row is otherwise untouched")
    void fillsEmpty() throws Exception {
        UUID id = UUID.randomUUID();
        String last = "Bello" + letters(8);
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted, email_encrypted,
                                       date_of_birth, kyc_status, created_by)
                VALUES (?, ?, 'DEMO_ENC:Ngozi', ?, 'DEMO_ENC:n@example.com', DATE '1990-01-01', 'ACTIVE', 'name-it')""",
                id, "NS-" + id.toString().substring(0, 8), "DEMO_ENC:" + last);
        Map<String, Object> before = jdbc.queryForMap("SELECT version, updated_at, updated_by FROM customers WHERE id = ?", id);
        assertThat(ids("search=" + last.toLowerCase())).isEmpty();

        assertThat(rebuilder.rebuild()).isGreaterThanOrEqualTo(1);

        assertThat(ids("search=ngozi+" + last.toLowerCase())).containsExactly(id.toString());
        Map<String, Object> after = jdbc.queryForMap("SELECT version, updated_at, updated_by FROM customers WHERE id = ?", id);
        assertThat(after).isEqualTo(before);
        assertThat(rebuilder.rebuild()).isZero();
    }

    @Test
    @DisplayName("a changed key (new key check value) re-indexes every customer, then records the new value")
    void keyChange() throws Exception {
        String kcv = jdbc.queryForObject("SELECT key_check FROM customer_name_index_state WHERE id = 1", String.class);
        Timestamp rebuiltBefore = jdbc.queryForObject("SELECT rebuilt_at FROM customer_name_index_state WHERE id = 1", Timestamp.class);
        jdbc.update("UPDATE customer_name_index_state SET key_check = 'old-key' WHERE id = 1");
        String[] before = storedIndex(ada);

        int customers = jdbc.queryForObject("SELECT count(*) FROM customers", Integer.class);
        assertThat(rebuilder.rebuild()).isEqualTo(customers);

        assertThat(jdbc.queryForObject("SELECT key_check FROM customer_name_index_state WHERE id = 1", String.class))
                .isEqualTo(kcv);
        assertThat(jdbc.queryForObject("SELECT rebuilt_at FROM customer_name_index_state WHERE id = 1", Timestamp.class))
                .isAfterOrEqualTo(rebuiltBefore);
        assertThat(storedIndex(ada)).isNotEqualTo(before);                 // fresh padding
        assertThat(ids("search=ade+ogun" + tagA)).containsExactly(ada.toString());
    }
}
