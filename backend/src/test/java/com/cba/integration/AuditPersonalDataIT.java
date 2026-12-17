package com.cba.integration;

import com.cba.customer.CustomerRepository;
import com.cba.openbanking.ConsentRepository;
import com.cba.openbanking.ConsentService;
import com.cba.openbanking.ConsentStatus;
import com.cba.openbanking.OpenBankingConsent;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The audit log never receives personal data or secrets (plan 2026-12-16-audit-log-personal-data).
 * {@code audit_log} is append-only and kept ten years, so a value written there can never be
 * removed. Every write path that used to pass a whole entity holding personal data is driven here —
 * over HTTP where an endpoint exists, through the service for the consent paths (a consent is
 * created by a TPP with a partner key) — and then every audit row written since the start is
 * searched for the values used.
 */
@DisplayName("Audit log — no personal data or secrets")
class AuditPersonalDataIT extends AbstractIntegrationTest {

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired CustomerRepository customers;
    @Autowired ConsentRepository consents;
    @Autowired ConsentService consentService;

    private static String letters(int n) {
        SecureRandom r = new SecureRandom();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) {
            b.append((char) ('a' + r.nextInt(26)));
        }
        return b.toString();
    }

    private static String digits(int n) {
        SecureRandom r = new SecureRandom();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) {
            b.append(r.nextInt(10));
        }
        return b.toString();
    }

    private String post(String path, Map<String, ?> body) throws Exception {
        ResponseEntity<String> r = rest.postForEntity(path, body, String.class);
        assertThat(r.getStatusCode().is2xxSuccessful()).as(path + " → " + r.getBody()).isTrue();
        return json.readTree(r.getBody()).get("data").get("id").asText();
    }

    private void put(String path, Map<String, ?> body) {
        ResponseEntity<String> r = rest.exchange(path, HttpMethod.PUT, new HttpEntity<>(body), String.class);
        assertThat(r.getStatusCode().is2xxSuccessful()).as(path + " → " + r.getBody()).isTrue();
    }

    @Test
    @DisplayName("no name, contact detail, document number, address, note, recipient or secret reaches audit_log")
    void noPersonalData() throws Exception {
        Timestamp start = jdbc.queryForObject("SELECT now() - interval '1 second'", Timestamp.class);
        String tag = letters(10);

        // Personal data and secrets, each unique to this run.
        String first = "Zainab" + tag;
        String last = "Okonkwo" + tag;
        String email = tag + "@mail.example";
        String phone = "+234803" + digits(7);
        String nationalId = "NIN" + digits(11);
        String beneficiaryName = "Benefo" + tag;
        String beneficiaryAccount = digits(10);
        String beneficiaryAccount2 = digits(10);
        String street = "12 " + tag + " Crescent";
        String city = "Ikeja" + tag;
        String postcode = "PC" + digits(6);
        String documentKey = "A" + digits(8);
        String noteText = "Spoke to " + first + " about arrears";
        String hookSecret = "whsec_" + tag + digits(12);
        String hookUrlToken = "tok" + digits(16);
        String mailMessage = "Dear " + first + ", your report";

        String customerId = post("/api/v1/customers", Map.of(
                "firstName", first, "lastName", last, "email", email, "phone", phone, "nationalId", nationalId));

        String beneficiaryId = post("/api/v1/clients/" + customerId + "/beneficiaries", Map.of(
                "name", beneficiaryName, "accountNumber", beneficiaryAccount, "bankNumber", "058",
                "transferLimit", 1000));
        put("/api/v1/clients/" + customerId + "/beneficiaries/" + beneficiaryId, Map.of(
                "name", beneficiaryName, "accountNumber", beneficiaryAccount2, "bankNumber", "058",
                "transferLimit", 1000));

        post("/api/v1/clients/" + customerId + "/addresses", Map.of(
                "addressType", "HOME", "addressLine1", street, "city", city, "postalCode", postcode,
                "countryCode", "NGA"));
        Map<String, Object> identifier = new HashMap<>();
        identifier.put("documentKey", documentKey);
        identifier.put("description", "passport of " + first);
        post("/api/v1/clients/" + customerId + "/identifiers", identifier);
        post("/api/v1/clients/" + customerId + "/notes", Map.of("note", noteText));

        post("/api/v1/hooks", Map.of("name", "hook-" + tag, "hookType", "WEB",
                "payloadUrl", "https://hooks.example/in?token=" + hookUrlToken, "secretKey", hookSecret,
                "events", List.of("CLIENT.CREATE"), "active", true));
        post("/api/v1/reportmailingjobs", Map.of("name", "job-" + tag, "recurrence", "FREQ=DAILY",
                "emailRecipients", email + ",other" + tag + "@mail.example", "reportName", "ActiveLoans",
                "outputType", "CSV", "emailSubject", "Report", "emailMessage", mailMessage, "active", true));
        post("/api/v1/makercheckers", Map.of("actionName", "CREATE", "entityName", "CLIENT",
                "commandAsJson", "{\"firstName\":\"" + first + "\",\"nationalId\":\"" + nationalId + "\"}"));

        // Consents carry the customer entity (decrypted names) — the #323 finding. Revoke one, expire another.
        var customer = customers.findById(UUID.fromString(customerId)).orElseThrow();
        OpenBankingConsent revoked = consent(customer, tag + "r", Instant.now().plus(30, ChronoUnit.DAYS));
        consentService.revoke(revoked, "customer asked at branch");
        consent(customer, tag + "e", Instant.now().minus(1, ChronoUnit.HOURS));
        consentService.expireDueConsents(Instant.now());

        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT entity_type, action, old_values::text AS old_values, new_values::text AS new_values
                FROM audit_log WHERE changed_at >= ?""", start);

        // The paths ran and were audited — the test can't pass by writing nothing.
        Set<String> written = new HashSet<>();
        rows.forEach(r -> written.add(r.get("entity_type") + "/" + r.get("action")));
        assertThat(written).contains("CUSTOMER/CREATED", "Beneficiary/CREATE", "Beneficiary/UPDATE",
                "ClientAddress/CREATE", "ClientIdentifier/CREATE", "Note/CREATE", "Hook/CREATE",
                "ReportMailingJob/CREATE", "MakerChecker/MAKE", "OpenBankingConsent/REVOKE",
                "OpenBankingConsent/EXPIRE");

        List<String> forbidden = List.of(first, last, email, phone, nationalId, beneficiaryName, beneficiaryAccount,
                beneficiaryAccount2, street, city, postcode, documentKey, noteText, hookSecret, hookUrlToken,
                mailMessage, tag + "@", "customer asked at branch");
        for (Map<String, Object> row : rows) {
            String values = (row.get("old_values") + " " + row.get("new_values")).toLowerCase(Locale.ROOT);
            for (String value : forbidden) {
                assertThat(values).as(row.get("entity_type") + "/" + row.get("action") + " must not contain " + value)
                        .doesNotContain(value.toLowerCase(Locale.ROOT));
            }
        }

        // What an auditor still sees: which personal fields changed, not their values.
        String beneficiaryUpdate = jdbc.queryForObject("""
                SELECT new_values::text FROM audit_log
                WHERE entity_type = 'Beneficiary' AND action = 'UPDATE' AND entity_id = ? AND changed_at >= ?""",
                String.class, beneficiaryId, start);
        assertThat(json.readTree(beneficiaryUpdate).get("changed").toString()).isEqualTo("[\"accountNumber\"]");
        String revokeEntry = jdbc.queryForObject("""
                SELECT new_values::text FROM audit_log
                WHERE entity_type = 'OpenBankingConsent' AND action = 'REVOKE' AND entity_id = ?""",
                String.class, revoked.getConsentId());
        assertThat(json.readTree(revokeEntry).get("customerId").asText()).isEqualTo(customerId);
        // The revoke reason is kept apart (erasable, cont. 102); the entry only points at it.
        String reasonId = json.readTree(revokeEntry).get("reasonId").asText();
        assertThat(jdbc.queryForObject("SELECT reason FROM decision_reasons WHERE id = ?::uuid", String.class, reasonId))
                .isEqualTo("customer asked at branch");
    }

    private OpenBankingConsent consent(com.cba.customer.Customer customer, String suffix, Instant expiry) {
        OpenBankingConsent c = new OpenBankingConsent();
        c.setConsentId("audit-it-" + suffix);
        c.setCustomer(customer);
        c.setTppClientId(UUID.randomUUID().toString());
        c.setScopes(List.of("accounts_read"));
        c.setStatus(ConsentStatus.AUTHORISED);
        c.setExpiryDate(expiry);
        return consents.save(c);
    }
}
