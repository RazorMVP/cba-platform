package com.cba.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Four-eyes approval over real HTTP and Postgres (decision M.1, cont. 101). The test profile signs
 * every request in as one user (dev bypass), so "another administrator" is made the way
 * ReportSandboxIT does it: by rewriting the row's maker in the database.
 */
@DisplayName("Maker-checker — maker and checker are the signed-in users, never the same one")
class MakerCheckerIT extends AbstractIntegrationTest {

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    private JsonNode body(ResponseEntity<String> r) throws Exception {
        return json.readTree(r.getBody());
    }

    private ResponseEntity<String> make(Map<String, Object> req) {
        return rest.postForEntity("/api/v1/makercheckers", req, String.class);
    }

    private Map<String, Object> request() {
        Map<String, Object> req = new HashMap<>();
        req.put("actionName", "CREATE");
        req.put("entityName", "CLIENT");
        req.put("commandAsJson", "{\"officeId\":\"" + UUID.randomUUID() + "\"}");
        return req;
    }

    @Test
    @DisplayName("make → maker is the signed-in user (a madeByUserId in the body is ignored); self-approval 403; another admin approves")
    void fourEyes() throws Exception {
        Map<String, Object> req = request();
        req.put("madeByUserId", UUID.randomUUID().toString());   // older clients sent this; it decides nothing now
        ResponseEntity<String> made = make(req);
        assertThat(made.getStatusCode().value()).as(made.getBody()).isEqualTo(201);
        JsonNode entry = body(made).get("data");
        String id = entry.get("id").asText();
        String me = entry.get("madeBy").asText();
        assertThat(me).isEqualTo("dev-bypass-admin");
        assertThat(entry.has("madeByUserId")).isFalse();
        assertThat(entry.get("commandAsJson").asText()).contains("officeId");

        // The maker can't decide their own request — either way.
        for (String command : new String[]{"approve", "reject"}) {
            ResponseEntity<String> self = rest.postForEntity("/api/v1/makercheckers/" + id + "?command=" + command,
                    null, String.class);
            assertThat(self.getStatusCode().value()).as(self.getBody()).isEqualTo(403);
            assertThat(self.getBody()).contains("SAME_USER");
        }
        // checkerUserId used to name the checker; naming someone else changes nothing.
        ResponseEntity<String> spoof = rest.postForEntity("/api/v1/makercheckers/" + id
                + "?command=approve&checkerUserId=" + UUID.randomUUID(), null, String.class);
        assertThat(spoof.getStatusCode().value()).isEqualTo(403);
        assertThat(jdbc.queryForObject("SELECT status FROM maker_checkers WHERE id = ?::uuid", String.class, id))
                .isEqualTo("PENDING");

        jdbc.update("UPDATE maker_checkers SET made_by = 'another-admin' WHERE id = ?::uuid", id);
        ResponseEntity<String> approved = rest.postForEntity("/api/v1/makercheckers/" + id + "?command=approve",
                null, String.class);
        assertThat(approved.getStatusCode().value()).as(approved.getBody()).isEqualTo(200);
        JsonNode decided = body(approved).get("data");
        assertThat(decided.get("status").asText()).isEqualTo("APPROVED");
        assertThat(decided.get("madeBy").asText()).isEqualTo("another-admin");
        assertThat(decided.get("checkedBy").asText()).isEqualTo(me);

        // A pre-V72 entry (maker unverified) can't be decided by anyone — the real maker could be the checker.
        String legacy = body(make(request())).get("data").get("id").asText();
        jdbc.update("UPDATE maker_checkers SET made_by = 'unverified:' || gen_random_uuid() WHERE id = ?::uuid", legacy);
        ResponseEntity<String> unverified = rest.postForEntity("/api/v1/makercheckers/" + legacy + "?command=approve",
                null, String.class);
        assertThat(unverified.getStatusCode().value()).isEqualTo(403);
        assertThat(unverified.getBody()).contains("UNVERIFIED_MAKER");
        assertThat(rest.exchange("/api/v1/makercheckers/" + legacy, org.springframework.http.HttpMethod.DELETE,
                null, String.class).getStatusCode().value()).isEqualTo(204);

        // Decided once; a second decision is refused.
        ResponseEntity<String> again = rest.postForEntity("/api/v1/makercheckers/" + id + "?command=reject",
                null, String.class);
        assertThat(again.getStatusCode().value()).isEqualTo(400);
        assertThat(again.getBody()).contains("NOT_PENDING");

        String audit = jdbc.queryForObject("""
                SELECT new_values::text FROM audit_log
                WHERE entity_type = 'MakerChecker' AND action = 'APPROVE' AND entity_id = ?""", String.class, id);
        assertThat(json.readTree(audit).get("checkedBy").asText()).isEqualTo(me);
    }

    @Test
    @DisplayName("list: status filter honoured, all statuses without one, unknown status 400")
    void listByStatus() throws Exception {
        String pending = body(make(request())).get("data").get("id").asText();
        String rejected = body(make(request())).get("data").get("id").asText();
        jdbc.update("UPDATE maker_checkers SET made_by = 'another-admin' WHERE id = ?::uuid", rejected);
        assertThat(rest.postForEntity("/api/v1/makercheckers/" + rejected + "?command=reject", null, String.class)
                .getStatusCode().value()).isEqualTo(200);

        String onlyPending = rest.getForObject("/api/v1/makercheckers?status=PENDING&size=500", String.class);
        assertThat(onlyPending).contains(pending).doesNotContain(rejected);
        String onlyRejected = rest.getForObject("/api/v1/makercheckers?status=REJECTED&size=500", String.class);
        assertThat(onlyRejected).contains(rejected).doesNotContain(pending);
        String all = rest.getForObject("/api/v1/makercheckers?size=500", String.class);
        assertThat(all).contains(pending).contains(rejected);
        assertThat(body(rest.getForEntity("/api/v1/makercheckers?size=500", String.class)).get("data").has("content"))
                .isTrue();

        ResponseEntity<String> bogus = rest.getForEntity("/api/v1/makercheckers?status=BOGUS", String.class);
        assertThat(bogus.getStatusCode().value()).isEqualTo(400);
        assertThat(bogus.getBody()).contains("INVALID_PARAMETER");
    }

    @Test
    @DisplayName("bad input is a 400, never a 500")
    void badInput() {
        Map<String, Object> noAction = request();
        noAction.remove("actionName");
        ResponseEntity<String> missing = make(noAction);
        assertThat(missing.getStatusCode().value()).as(missing.getBody()).isEqualTo(400);

        Map<String, Object> notJson = request();
        notJson.put("commandAsJson", "not json");
        ResponseEntity<String> invalid = make(notJson);
        assertThat(invalid.getStatusCode().value()).isEqualTo(400);
        assertThat(invalid.getBody()).contains("INVALID_COMMAND_JSON");

        Map<String, Object> noCommand = request();
        noCommand.remove("commandAsJson");
        assertThat(make(noCommand).getStatusCode().value()).isEqualTo(400);

        ResponseEntity<String> unknown = rest.postForEntity("/api/v1/makercheckers/" + UUID.randomUUID()
                + "?command=execute", null, String.class);
        assertThat(unknown.getStatusCode().value()).isEqualTo(400);
        assertThat(unknown.getBody()).contains("UNKNOWN_COMMAND");
    }
}
