package com.cba.integration;

import com.cba.customer.CustomerRepository;
import com.cba.openbanking.ConsentRepository;
import com.cba.openbanking.ConsentStatus;
import com.cba.openbanking.OpenBankingConsent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Decision reasons are kept out of the append-only audit log and can be erased (decision R.1,
 * cont. 102). Each reason carries a token unique to this run; afterwards no audit_log row may
 * contain one, and a redacted reason must be gone from decision_reasons and from the copy on the
 * decision's own row.
 */
@DisplayName("Decision reasons — out of the audit log, readable by an admin, erasable")
class DecisionReasonIT extends AbstractIntegrationTest {

    static final UUID DEMO_CUSTOMER = UUID.fromString("30000000-0000-0000-0000-000000000001");
    static final UUID SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired CustomerRepository customers;
    @Autowired ConsentRepository consents;

    private UUID account() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', ?, 'USD', DATE '2025-01-01', 'decision-reason-it')""",
                id, "DR-" + id.toString().substring(0, 8), DEMO_CUSTOMER, SAVINGS_PRODUCT, new BigDecimal("900.00"));
        return id;
    }

    private JsonNode data(ResponseEntity<String> r) throws Exception {
        assertThat(r.getStatusCode().is2xxSuccessful()).as(r.getBody()).isTrue();
        return json.readTree(r.getBody()).get("data");
    }

    private String reasonIdOf(String entityType, String entityId, String action) throws Exception {
        String values = jdbc.queryForObject("""
                SELECT new_values::text FROM audit_log WHERE entity_type = ? AND entity_id = ? AND action = ?""",
                String.class, entityType, entityId, action);
        return json.readTree(values).get("reasonId").asText();
    }

    private ResponseEntity<String> redact(String reasonId, String basis) {
        return rest.postForEntity("/api/v1/decision-reasons/" + reasonId + "/redact",
                Map.of("basis", basis, "reference", "DPO-2026/17"), String.class);
    }

    @Test
    @DisplayName("hold, suspension and consent revoke: reasons kept apart, readable, redactable — never in audit_log")
    void reasons() throws Exception {
        Timestamp start = jdbc.queryForObject("SELECT now() - interval '1 second'", Timestamp.class);
        String run = UUID.randomUUID().toString().substring(0, 8);
        String holdReason = "hold " + run + " — his brother says the card was stolen";
        String suspendReason = "suspend " + run + " — complaint from Mrs Okafor";
        String revokeReason = "revoke " + run + " — customer asked at branch";

        // 1. Account hold (copy kept on account_holds.reason)
        UUID account = account();
        String holdId = data(rest.postForEntity("/api/v1/accounts/" + account + "/holds",
                Map.of("amount", 100, "reason", holdReason), String.class)).get("id").asText();
        String holdReasonId = reasonIdOf("ACCOUNT_HOLD", holdId, "HOLD_PLACED");

        // 2. Partner suspension (copy kept on partner_organizations.suspension_reason)
        UUID org = UUID.randomUUID();
        jdbc.update("INSERT INTO partner_organizations (id, name, status, tier, environment) VALUES (?, ?, 'PRODUCTION', 'PRO', 'PRODUCTION')",
                org, "DR-IT " + org);
        data(rest.postForEntity("/api/v1/partners/" + org + "/suspend", Map.of("reason", suspendReason), String.class));
        String suspendReasonId = reasonIdOf("PartnerOrganization", org.toString(), "SUSPEND");

        // 3. Consent revoke (no other copy — before R.1 the audit entry was the only one)
        OpenBankingConsent c = new OpenBankingConsent();
        c.setConsentId("dr-it-" + UUID.randomUUID().toString().substring(0, 8));   // not the run token: the id is rightly audited
        c.setCustomer(customers.findById(DEMO_CUSTOMER).orElseThrow());
        c.setTppClientId(UUID.randomUUID().toString());
        c.setScopes(List.of("accounts_read"));
        c.setStatus(ConsentStatus.AUTHORISED);
        c.setExpiryDate(Instant.now().plus(30, ChronoUnit.DAYS));
        consents.save(c);
        data(rest.postForEntity("/api/v1/open-banking/consents/" + c.getConsentId() + "/revoke",
                Map.of("reason", revokeReason), String.class));
        String revokeReasonId = reasonIdOf("OpenBankingConsent", c.getConsentId(), "REVOKE");

        // The audit log has none of them.
        List<String> rows = jdbc.queryForList("""
                SELECT coalesce(old_values::text, '') || ' ' || coalesce(new_values::text, '')
                FROM audit_log WHERE changed_at >= ?""", String.class, start);
        assertThat(rows).isNotEmpty().noneMatch(v -> v.contains(run));

        // An admin reads them by the id the audit entry records, or by record.
        assertThat(data(rest.getForEntity("/api/v1/decision-reasons/" + holdReasonId, String.class))
                .get("reason").asText()).isEqualTo(holdReason);
        JsonNode forConsent = data(rest.getForEntity("/api/v1/decision-reasons?entityType=OpenBankingConsent&entityId="
                + c.getConsentId(), String.class));
        assertThat(forConsent).hasSize(1);
        assertThat(forConsent.get(0).get("reason").asText()).isEqualTo(revokeReason);
        assertThat(forConsent.get(0).get("id").asText()).isEqualTo(revokeReasonId);

        // Redact the hold reason: gone here and from the hold's own row; who/when kept.
        JsonNode redacted = data(redact(holdReasonId, "DATA_SUBJECT_REQUEST"));
        assertThat(redacted.get("reason").isNull()).isTrue();
        assertThat(redacted.get("redacted").asBoolean()).isTrue();
        assertThat(redacted.get("givenBy").asText()).isNotBlank();
        assertThat(jdbc.queryForObject("SELECT reason FROM account_holds WHERE id = ?::uuid", String.class, holdId))
                .isEqualTo("[redacted]");

        // Redact the suspension reason: the org's copy is cleared too.
        data(redact(suspendReasonId, "DPO_INSTRUCTION"));
        assertThat(jdbc.queryForObject("SELECT suspension_reason FROM partner_organizations WHERE id = ?", String.class, org))
                .isNull();

        // Once only; an invalid basis is a 400.
        ResponseEntity<String> again = redact(holdReasonId, "DATA_SUBJECT_REQUEST");
        assertThat(again.getStatusCode().value()).isEqualTo(409);
        assertThat(again.getBody()).contains("ALREADY_REDACTED");
        ResponseEntity<String> badBasis = redact(revokeReasonId, "BECAUSE");
        assertThat(badBasis.getStatusCode().value()).as(badBasis.getBody()).isEqualTo(400);   // was a 500 before cont. 102
        assertThat(badBasis.getBody()).contains("INVALID_FIELD").contains("basis");
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<String> notJson = rest.postForEntity("/api/v1/decision-reasons/" + revokeReasonId + "/redact",
                new HttpEntity<>("not json", headers), String.class);
        assertThat(notJson.getStatusCode().value()).isEqualTo(400);
        assertThat(notJson.getBody()).contains("MALFORMED_REQUEST");
        ResponseEntity<String> noEntityId = rest.getForEntity("/api/v1/decision-reasons?entityType=Loan", String.class);
        assertThat(noEntityId.getStatusCode().value()).isEqualTo(400);
        assertThat(noEntityId.getBody()).contains("MISSING_PARAMETER").contains("entityId");

        // No trace of the redacted texts anywhere they could still be read.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM decision_reasons WHERE reason LIKE ?", Integer.class,
                "%" + run + "%")).isEqualTo(1);   // only the unredacted consent reason
        List<String> afterRows = jdbc.queryForList("""
                SELECT coalesce(new_values::text, '') FROM audit_log WHERE changed_at >= ?""", String.class, start);
        assertThat(afterRows).noneMatch(v -> v.contains(run));
    }
}
