package com.cba.integration;

import com.cba.common.time.BankTime;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Wave 3c PR 1a: the accounting screens' contracts. Before it the GL accounts screen's Create / Edit / Enable /
 * Disable had no endpoint (405), provisioning criteria failed to serialise and every save switched the criteria off,
 * the GL closures list returned an entity with a lazy office, and financial activity mappings came without their
 * GL code and name. Plan {@code docs/plans/2026-12-24-restyle-wave-3c-gl-cards-reports-treasury.md}.
 */
class AccountingContractsIT extends AbstractIntegrationTest {

    static final UUID ASSETS_HEADER = UUID.fromString("30000000-0000-0000-0000-000000000001"); // 1000, HEADER
    static final UUID CASH_ON_HAND = UUID.fromString("30000000-0000-0000-0000-000000000002");  // 1001, DETAIL, mapped
    static final UUID HEAD_OFFICE = UUID.fromString("10000000-0000-0000-0000-000000000001");
    static final String CBN = "CBN Prudential";

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    /** Provisioning criteria and GL closures are shared by every test in the database: put them back. */
    @AfterEach
    void restore() {
        jdbc.update("UPDATE provisioning_criteria SET is_active = (criteria_name = ?)", CBN);
        jdbc.update("DELETE FROM provisioning_criteria_definitions WHERE criteria_id IN "
                + "(SELECT id FROM provisioning_criteria WHERE criteria_name LIKE 'IT %')");
        jdbc.update("DELETE FROM provisioning_criteria WHERE criteria_name LIKE 'IT %'");
        jdbc.update("DELETE FROM gl_closures WHERE closing_date = DATE '2001-01-31'");
    }

    // ── GL accounts ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("a GL account can be created and edited; the list carries parentId and parentName; codes are unique")
    void glAccountCreateEdit() throws Exception {
        String code = code();
        JsonNode created = ok(HttpMethod.POST, "/api/v1/glaccounts", glAccount(code, "IT Petty Cash", "ASSET", ASSETS_HEADER));
        String id = created.get("id").asText();
        assertThat(created.get("glCode").asText()).isEqualTo(code);
        assertThat(created.get("parentId").asText()).isEqualTo(ASSETS_HEADER.toString());
        assertThat(created.get("parentName").asText()).isEqualTo("Assets");
        assertThat(created.has("parent")).as("no nested entity").isFalse();

        JsonNode listed = find(ok(HttpMethod.GET, "/api/v1/glaccounts", null), id);
        assertThat(listed.get("usage").asText()).isEqualTo("DETAIL");

        JsonNode edited = ok(HttpMethod.PUT, "/api/v1/glaccounts/" + id, glAccount(code, "IT Petty Cash — branch", "ASSET", ASSETS_HEADER));
        assertThat(edited.get("name").asText()).isEqualTo("IT Petty Cash — branch");

        assertThat(error(HttpMethod.POST, "/api/v1/glaccounts", glAccount(code, "Another", "ASSET", null), 409))
                .isEqualTo("GL_CODE_EXISTS");
        // The parent must be a header account of the same type.
        assertThat(error(HttpMethod.POST, "/api/v1/glaccounts", glAccount(code(), "Bad parent", "ASSET", CASH_ON_HAND), 400))
                .isEqualTo("INVALID_PARENT");
        assertThat(error(HttpMethod.POST, "/api/v1/glaccounts", glAccount(code(), "Wrong type", "LIABILITY", ASSETS_HEADER), 400))
                .isEqualTo("INVALID_PARENT");
    }

    @Test
    @DisplayName("an account with postings keeps its type; with a balance it can't be disabled; at zero it can, and comes back")
    void glAccountPostingsAndDisable() throws Exception {
        String code = code();
        String id = ok(HttpMethod.POST, "/api/v1/glaccounts", glAccount(code, "IT Suspense", "ASSET", null)).get("id").asText();

        JsonNode journal = ok(HttpMethod.POST, "/api/v1/journalentries", Map.of(
                "transactionDate", BankTime.today().toString(), "currencyCode", "USD",
                "debits", List.of(Map.of("glCode", code, "amount", 10)),
                "credits", List.of(Map.of("glCode", "1001", "amount", 10))));

        assertThat(error(HttpMethod.PUT, "/api/v1/glaccounts/" + id, glAccount(code, "IT Suspense", "EXPENSE", null), 409))
                .as("IAS 1 §29: an account with postings can't be reclassified").isEqualTo("GL_ACCOUNT_HAS_POSTINGS");
        assertThat(error(HttpMethod.POST, "/api/v1/glaccounts/" + id + "?command=disable", null, 409))
                .isEqualTo("GL_ACCOUNT_HAS_BALANCE");

        ok(HttpMethod.POST, "/api/v1/journalentries/" + journal.get(0).get("id").asText() + "/reverse", Map.of());
        JsonNode disabled = ok(HttpMethod.POST, "/api/v1/glaccounts/" + id + "?command=disable", null);
        assertThat(disabled.get("disabled").asBoolean()).isTrue();
        assertThat(ids(ok(HttpMethod.GET, "/api/v1/glaccounts", null))).doesNotContain(id);
        assertThat(ids(ok(HttpMethod.GET, "/api/v1/glaccounts?includeDisabled=true", null))).contains(id);

        assertThat(ok(HttpMethod.POST, "/api/v1/glaccounts/" + id + "?command=enable", null).get("disabled").asBoolean()).isFalse();
        assertThat(error(HttpMethod.POST, "/api/v1/glaccounts/" + id + "?command=archive", null, 400)).isEqualTo("UNKNOWN_COMMAND");
    }

    @Test
    @DisplayName("an account something points at (a rule, a financial activity, a product…) can't be disabled: every posting through it would fail")
    void glAccountInUse() throws Exception {
        // A fresh account with no postings, so the balance rule can't be what refuses it (other tests post to 1001).
        String code = code();
        String id = ok(HttpMethod.POST, "/api/v1/glaccounts", glAccount(code, "IT Rule Target", "ASSET", null)).get("id").asText();
        String rule = "IT rule " + code;
        jdbc.update("INSERT INTO accounting_rules (name, debit_account_id) VALUES (?, ?::uuid)", rule, id);
        try {
            assertThat(error(HttpMethod.POST, "/api/v1/glaccounts/" + id + "?command=disable", null, 409))
                    .isEqualTo("GL_ACCOUNT_IN_USE");
            assertThat(jdbc.queryForObject("SELECT disabled FROM gl_accounts WHERE id = ?::uuid", Boolean.class, id)).isFalse();
        } finally {
            jdbc.update("DELETE FROM accounting_rules WHERE name = ?", rule);
        }
        assertThat(ok(HttpMethod.POST, "/api/v1/glaccounts/" + id + "?command=disable", null).get("disabled").asBoolean())
                .as("nothing points at it any more").isTrue();
    }

    // ── Provisioning criteria ─────────────────────────────────────────────────

    @Test
    @DisplayName("the criteria list is a page of DTOs with GL codes; a save that leaves active out keeps it")
    void provisioningReadAndKeepActive() throws Exception {
        JsonNode cbn = cbn();
        assertThat(cbn.get("active").asBoolean()).isTrue();
        JsonNode band = cbn.get("definitions").get(0);
        assertThat(band.has("criteria")).as("no back-reference").isFalse();
        assertThat(band.get("liabilityAccountId").isNull() || band.has("liabilityAccountCode")).isTrue();

        Map<String, Object> body = criteria(CBN, definitionsOf(cbn));     // no "active"
        JsonNode saved = ok(HttpMethod.PUT, "/api/v1/provisioningcriteria/" + cbn.get("id").asText(), body);
        assertThat(saved.get("active").asBoolean()).as("left out = unchanged").isTrue();
        assertThat(activeNames()).containsExactly(CBN);

        JsonNode created = ok(HttpMethod.POST, "/api/v1/provisioningcriteria", criteria("IT draft bands", definitionsOf(cbn)));
        assertThat(created.get("active").asBoolean()).as("a new criteria starts inactive").isFalse();
        assertThat(activeNames()).containsExactly(CBN);
    }

    @Test
    @DisplayName("exactly one criteria is active: activating one switches the other off; the active one can't be switched off or deleted")
    void provisioningExactlyOneActive() throws Exception {
        JsonNode cbn = cbn();
        String cbnId = cbn.get("id").asText();
        List<Map<String, Object>> bands = definitionsOf(cbn);

        Map<String, Object> off = criteria(CBN, bands);
        off.put("active", false);
        assertThat(error(HttpMethod.PUT, "/api/v1/provisioningcriteria/" + cbnId, off, 409))
                .isEqualTo("PROVISIONING_CRITERIA_REQUIRED");
        assertThat(error(HttpMethod.DELETE, "/api/v1/provisioningcriteria/" + cbnId, null, 409))
                .isEqualTo("PROVISIONING_CRITERIA_REQUIRED");

        Map<String, Object> next = criteria("IT bank bands", bands);
        next.put("active", true);
        String nextId = ok(HttpMethod.POST, "/api/v1/provisioningcriteria", next).get("id").asText();
        assertThat(activeNames()).containsExactly("IT bank bands");

        Map<String, Object> back = criteria(CBN, bands);
        back.put("active", true);
        ok(HttpMethod.PUT, "/api/v1/provisioningcriteria/" + cbnId, back);
        assertThat(activeNames()).containsExactly(CBN);
        assertThat(call(HttpMethod.DELETE, "/api/v1/provisioningcriteria/" + nextId, null).getStatusCode().value()).isEqualTo(204);
    }

    @Test
    @DisplayName("bands must make sense: from ≤ to, 0–100 %, no overlap")
    void provisioningBands() throws Exception {
        assertThat(error(HttpMethod.POST, "/api/v1/provisioningcriteria",
                criteria("IT backwards", List.of(band("A", 90, 30, 10))), 400)).isEqualTo("INVALID_PROVISIONING_BAND");
        assertThat(error(HttpMethod.POST, "/api/v1/provisioningcriteria",
                criteria("IT too much", List.of(band("A", 0, 30, 101))), 400)).isEqualTo("INVALID_PROVISIONING_BAND");
        assertThat(error(HttpMethod.POST, "/api/v1/provisioningcriteria",
                criteria("IT overlap", List.of(band("A", 0, 90, 2), band("B", 90, 180, 10))), 400))
                .isEqualTo("INVALID_PROVISIONING_BAND");
    }

    // ── GL closures, financial activities ─────────────────────────────────────

    @Test
    @DisplayName("GL closures list and create answer with officeName and closedBy, not the entity")
    void glClosures() throws Exception {
        JsonNode created = okParams("/api/v1/glclosures?officeId=" + HEAD_OFFICE + "&closingDate=2001-01-31&comments=IT year end");
        assertThat(created.get("officeId").asText()).isEqualTo(HEAD_OFFICE.toString());
        assertThat(created.get("officeName").asText()).isEqualTo("Head Office");
        assertThat(created.get("closedBy").asText()).isNotBlank();
        assertThat(created.has("office")).isFalse();

        JsonNode list = ok(HttpMethod.GET, "/api/v1/glclosures?officeId=" + HEAD_OFFICE, null);
        JsonNode row = find(list, created.get("id").asText());
        assertThat(row.get("closingDate").asText()).isEqualTo("2001-01-31");
        assertThat(row.get("comments").asText()).isEqualTo("IT year end");
    }

    @Test
    @DisplayName("financial activity mappings carry the GL account's id, code, name and type")
    void financialActivities() throws Exception {
        JsonNode list = ok(HttpMethod.GET, "/api/v1/financialactivityaccounts", null);
        JsonNode savings = null;
        for (JsonNode m : list) if (m.get("financialActivity").asText().equals("LIABILITY_SAVINGS_CONTROL")) savings = m;
        assertThat(savings).isNotNull();
        assertThat(savings.get("glAccountId").asText()).isNotBlank();
        assertThat(savings.get("glCode").asText()).isNotBlank();
        assertThat(savings.get("glAccountName").asText()).isNotBlank();
        assertThat(savings.get("glAccountType").asText()).isEqualTo("LIABILITY");
        assertThat(savings.has("glAccount")).as("no nested entity").isFalse();
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private static String code() {
        return "9T" + ThreadLocalRandom.current().nextInt(100_000, 999_999);
    }

    private static Map<String, Object> glAccount(String code, String name, String type, UUID parent) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("glCode", code);
        m.put("name", name);
        m.put("accountType", type);
        m.put("usage", "DETAIL");
        m.put("manualEntriesAllowed", true);
        if (parent != null) m.put("parentId", parent.toString());
        return m;
    }

    private JsonNode cbn() throws Exception {
        JsonNode page = ok(HttpMethod.GET, "/api/v1/provisioningcriteria?size=100", null);
        assertThat(page.has("content")).as("a Spring page").isTrue();
        for (JsonNode c : page.get("content")) if (c.get("criteriaName").asText().equals(CBN)) return c;
        throw new AssertionError("CBN Prudential not listed: " + page);
    }

    private List<String> activeNames() {
        return jdbc.queryForList("SELECT criteria_name FROM provisioning_criteria WHERE is_active", String.class);
    }

    private static Map<String, Object> criteria(String name, List<Map<String, Object>> definitions) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("criteriaName", name);
        m.put("definitions", definitions);
        return m;
    }

    private static Map<String, Object> band(String name, int min, int max, int percent) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("categoryName", name);
        m.put("minAge", min);
        m.put("maxAge", max);
        m.put("provisionPercentage", percent);
        return m;
    }

    private static List<Map<String, Object>> definitionsOf(JsonNode criteria) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (JsonNode d : criteria.get("definitions")) {
            Map<String, Object> m = band(d.get("categoryName").asText(), d.get("minAge").asInt(), d.get("maxAge").asInt(), 0);
            m.put("provisionPercentage", d.get("provisionPercentage").decimalValue());
            if (d.hasNonNull("liabilityAccountId")) m.put("liabilityAccountId", d.get("liabilityAccountId").asText());
            if (d.hasNonNull("expenseAccountId")) m.put("expenseAccountId", d.get("expenseAccountId").asText());
            out.add(m);
        }
        return out;
    }

    private static List<String> ids(JsonNode list) {
        List<String> out = new ArrayList<>();
        list.forEach(n -> out.add(n.get("id").asText()));
        return out;
    }

    private static JsonNode find(JsonNode list, String id) {
        for (JsonNode n : list) if (n.get("id").asText().equals(id)) return n;
        throw new AssertionError(id + " not in " + list);
    }

    private JsonNode ok(HttpMethod method, String path, Object body) throws Exception {
        ResponseEntity<String> r = call(method, path, body);
        assertThat(r.getStatusCode().is2xxSuccessful()).as(method + " " + path + " → " + r.getBody()).isTrue();
        return json.readTree(r.getBody()).path("data");
    }

    private JsonNode okParams(String pathWithQuery) throws Exception {
        return ok(HttpMethod.POST, pathWithQuery, null);
    }

    private String error(HttpMethod method, String path, Object body, int status) throws Exception {
        ResponseEntity<String> r = call(method, path, body);
        assertThat(r.getStatusCode().value()).as(method + " " + path + " → " + r.getBody()).isEqualTo(status);
        return json.readTree(r.getBody()).path("errors").get(0).path("code").asText();
    }

    private ResponseEntity<String> call(HttpMethod method, String path, Object body) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String payload = body == null ? null : json.writeValueAsString(body);
        return rest.exchange(path, method, new HttpEntity<>(payload, headers), String.class);
    }
}
