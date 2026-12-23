package com.cba.integration;

import com.cba.common.time.BankTime;
import com.cba.loan.LoanService;
import com.cba.loan.dto.LoanApplicationRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L.4: loan fees within the regulator's caps, which are dated rules the bank keeps up to date. Before L.4 any fee
 * was booked — a 10 % management fee, a penalty the day after a due date.
 */
class ChargeCapIT extends AbstractIntegrationTest {

    static final UUID DEMO_CUSTOMER = UUID.fromString("30000000-0000-0000-0000-000000000001");
    static final UUID USD_SAVINGS = UUID.fromString("10000000-0000-0000-0000-000000000001");
    static final UUID KES_SAVINGS = UUID.fromString("10000000-0000-0000-0000-000000000004");
    static final UUID USD_LOAN_PRODUCT = UUID.fromString("20000000-0000-0000-0000-000000000001");
    static final UUID KES_LOAN_PRODUCT = UUID.fromString("20000000-0000-0000-0000-000000000004");

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired LoanService loanService;

    OffsetDateTime started;

    @BeforeEach
    void mark() {
        started = jdbc.queryForObject("SELECT now()", OffsetDateTime.class);
    }

    /** The rules are shared by every test in the database: put the seven 2020 rules back as V90 seeded them. */
    @AfterEach
    void restoreRules() {
        jdbc.update("DELETE FROM charge_caps WHERE created_at >= ?", started);
        jdbc.update("UPDATE charge_caps SET effective_to = NULL WHERE effective_from = DATE '2020-01-01'");
    }

    @Test
    @DisplayName("the seven 2020 rules are seeded, with their sources; today's list has them all")
    void seeded() throws Exception {
        JsonNode list = ok(HttpMethod.GET, "/api/v1/charge-caps?date=" + today(), null);
        assertThat(list.size()).isEqualTo(7);
        assertThat(rule("MANAGEMENT_FEE", "ANY").get("source").asText()).contains("§2.2.1");
        assertThat(rule("PENAL_CHARGE", "FOREIGN").get("maxPercent").decimalValue()).isEqualByComparingTo("0.25");
        assertThat(rule("PENAL_CHARGE", "LOCAL").get("graceDays").asInt()).isEqualTo(7);
    }

    @Test
    @DisplayName("management fee: the product's fee + disbursement charges up to exactly 1 %, one cent more refused — on adding, and at disbursement")
    void managementFee() throws Exception {
        UUID loan = approved(USD_LOAN_PRODUCT, account("USD", USD_SAVINGS), "1200.00");   // product fee 5.00; 1 % = 12.00
        UUID fee = definition("FLAT", "DISBURSEMENT", "7.00", false, null);
        addCharge(loan, fee, null);
        UUID cent = definition("FLAT", "DISBURSEMENT", "0.01", false, null);
        assertThat(error(HttpMethod.POST, "/api/v1/loans/" + loan + "/charges", body("chargeDefinitionId", cent), 400))
                .isEqualTo("CHARGE_EXCEEDS_CAP");

        // A charge that got in without the check (data from before L.4): disbursement refuses, nothing posted.
        jdbc.update("""
                INSERT INTO loan_charges (id, loan_id, name, currency_code, charge_time_type, charge_calculation, amount,
                                          amount_outstanding, penalty, paid, waived, suspended)
                VALUES (?, ?, 'legacy fee', 'USD', 'DISBURSEMENT', 'FLAT', 1.00, 1.00, false, false, false, false)""",
                UUID.randomUUID(), loan);
        assertThat(error(HttpMethod.PUT, "/api/v1/loans/" + loan + "/disburse", null, 400)).isEqualTo("CHARGE_EXCEEDS_CAP");
        assertThat(jdbc.queryForObject("SELECT status FROM loans WHERE id = ?", String.class, loan)).isEqualTo("APPROVED");
    }

    @Test
    @DisplayName("total lending fees: fees within their own caps but above 2 % together are refused")
    void totalLendingFees() throws Exception {
        UUID loan = disbursed(USD_LOAN_PRODUCT, account("USD", USD_SAVINGS), "1200.00");   // origination 5.00; 2 % = 24.00
        addCharge(loan, definition("FLAT", "SPECIFIED_DUE_DATE", "10.00", false, null), null);
        addCharge(loan, definition("FLAT", "SPECIFIED_DUE_DATE", "9.00", false, null), null);
        UUID cent = definition("FLAT", "SPECIFIED_DUE_DATE", "0.01", false, null);
        assertThat(error(HttpMethod.POST, "/api/v1/loans/" + loan + "/charges", body("chargeDefinitionId", cent), 400))
                .isEqualTo("CHARGE_EXCEEDS_CAP");
    }

    @Test
    @DisplayName("penal: refused 5 days after the due date; after the 7-day grace period up to 1 % of the unpaid amount; a foreign-currency loan 0.25 %")
    void penal() throws Exception {
        UUID loan = disbursed(USD_LOAN_PRODUCT, account("USD", USD_SAVINGS), "1200.00");
        moveFirstDueDate(loan, today().minusDays(5));
        UUID oneCent = definition("FLAT", "SPECIFIED_DUE_DATE", "0.01", true, null);
        assertThat(error(HttpMethod.POST, "/api/v1/loans/" + loan + "/charges", body("chargeDefinitionId", oneCent), 400))
                .isEqualTo("CHARGE_EXCEEDS_CAP");
        // A penalty is recognised the day it is added: a future due date doesn't move the check (commit security review).
        assertThat(error(HttpMethod.POST, "/api/v1/loans/" + loan + "/charges",
                body("chargeDefinitionId", oneCent, "dueDate", today().plusDays(60).toString()), 400))
                .isEqualTo("CHARGE_EXCEEDS_CAP");

        moveFirstDueDate(loan, today().minusDays(8));
        BigDecimal max = unpaidFirst(loan).movePointLeft(2).setScale(2, RoundingMode.HALF_EVEN);
        UUID atCap = definition("FLAT", "SPECIFIED_DUE_DATE", max.toPlainString(), true, null);
        addCharge(loan, atCap, null);
        assertThat(error(HttpMethod.POST, "/api/v1/loans/" + loan + "/charges", body("chargeDefinitionId", oneCent), 400))
                .isEqualTo("CHARGE_EXCEEDS_CAP");

        UUID kes = disbursed(KES_LOAN_PRODUCT, account("KES", KES_SAVINGS), "10000.00");
        moveFirstDueDate(kes, today().minusDays(10));
        BigDecimal kesMax = unpaidFirst(kes).multiply(new BigDecimal("0.25")).movePointLeft(2)
                .setScale(2, RoundingMode.HALF_EVEN);
        UUID kesAbove = definition("FLAT", "SPECIFIED_DUE_DATE", kesMax.add(new BigDecimal("0.01")).toPlainString(), true,
                null, "KES");
        assertThat(error(HttpMethod.POST, "/api/v1/loans/" + kes + "/charges", body("chargeDefinitionId", kesAbove), 400))
                .isEqualTo("CHARGE_EXCEEDS_CAP");
        addCharge(kes, definition("FLAT", "SPECIFIED_DUE_DATE", kesMax.toPlainString(), true, null, "KES"), null);
    }

    @Test
    @DisplayName("a revision: the old rule ends today, a 0.5 % rule starts tomorrow — a fee today is checked at 1 %, one due tomorrow at 0.5 %")
    void revision() throws Exception {
        JsonNode old = rule("MANAGEMENT_FEE", "ANY");
        ok(HttpMethod.PUT, "/api/v1/charge-caps/" + old.get("id").asText(), ruleBody("MANAGEMENT_FEE", "ANY", "1",
                null, "2020-01-01", today().toString(), old.get("source").asText()));
        JsonNode next = ok(HttpMethod.POST, "/api/v1/charge-caps", ruleBody("MANAGEMENT_FEE", "ANY", "0.5", null,
                today().plusDays(1).toString(), null, "Revised guide (test)"));
        assertThat(next.get("editable").asBoolean()).isTrue();

        UUID management = definition("FLAT", "SPECIFIED_DUE_DATE", "7.00", false, "MANAGEMENT_FEE");
        UUID today = approved(USD_LOAN_PRODUCT, account("USD", USD_SAVINGS), "1200.00");    // 5.00 + 7.00 = 1 %
        addCharge(today, management, null);
        UUID tomorrow = approved(USD_LOAN_PRODUCT, account("USD", USD_SAVINGS), "1200.00"); // 0.5 % = 6.00
        assertThat(error(HttpMethod.POST, "/api/v1/loans/" + tomorrow + "/charges",
                body("chargeDefinitionId", management, "dueDate", today().plusDays(1).toString()), 400))
                .isEqualTo("CHARGE_EXCEEDS_CAP");
        addCharge(tomorrow, definition("FLAT", "SPECIFIED_DUE_DATE", "1.00", false, "MANAGEMENT_FEE"), today().plusDays(1));

        // A rule in force keeps its numbers; two rules never cover the same day; only a future rule can be deleted.
        assertThat(error(HttpMethod.PUT, "/api/v1/charge-caps/" + old.get("id").asText(), ruleBody("MANAGEMENT_FEE",
                "ANY", "2", null, "2020-01-01", today().toString(), old.get("source").asText()), 409))
                .isEqualTo("CHARGE_CAP_IN_FORCE");
        assertThat(error(HttpMethod.POST, "/api/v1/charge-caps", ruleBody("MANAGEMENT_FEE", "LOCAL", "0.8", null,
                today().plusDays(30).toString(), null, "overlap"), 400)).isEqualTo("OVERLAPPING_CAPS");
        assertThat(error(HttpMethod.DELETE, "/api/v1/charge-caps/" + old.get("id").asText(), null, 409))
                .isEqualTo("CHARGE_CAP_IN_FORCE");
        ok(HttpMethod.DELETE, "/api/v1/charge-caps/" + next.get("id").asText(), null);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'CHARGE_CAP' AND changed_at >= ?",
                Integer.class, started)).isEqualTo(3);
    }

    @Test
    @DisplayName("the 2026 shape: the fee rules and the total end, the penal rules stay — a 3 % fee passes, penal is still capped")
    void guide2026() throws Exception {
        for (String category : new String[] {"MANAGEMENT_FEE", "FACILITY_ENHANCEMENT_FEE", "RESTRUCTURING_FEE",
                "COMMITMENT_FEE", "TOTAL_LENDING_FEES"}) {
            JsonNode r = rule(category, "ANY");
            ok(HttpMethod.PUT, "/api/v1/charge-caps/" + r.get("id").asText(), ruleBody(category, "ANY",
                    r.get("maxPercent").decimalValue().toPlainString(), null, "2020-01-01", today().toString(),
                    r.get("source").asText()));
        }
        UUID loan = disbursed(USD_LOAN_PRODUCT, account("USD", USD_SAVINGS), "1200.00");
        addCharge(loan, definition("FLAT", "SPECIFIED_DUE_DATE", "36.00", false, null), today().plusDays(1));

        moveFirstDueDate(loan, today().minusDays(3));
        UUID penalty = definition("FLAT", "SPECIFIED_DUE_DATE", "1.00", true, null);
        assertThat(error(HttpMethod.POST, "/api/v1/loans/" + loan + "/charges", body("chargeDefinitionId", penalty), 400))
                .isEqualTo("CHARGE_EXCEEDS_CAP");
    }

    @Test
    @DisplayName("refused when saved: a 1.5 % management fee, a category on a savings charge, grace days on a fee rule, a rule starting yesterday")
    void definitionsAndRules() throws Exception {
        assertThat(error(HttpMethod.POST, "/api/v1/charges", definitionBody("PERCENT_OF_AMOUNT", "SPECIFIED_DUE_DATE",
                "1.5", false, "MANAGEMENT_FEE", "USD"), 400)).isEqualTo("CHARGE_EXCEEDS_CAP");
        Map<String, Object> savings = definitionBody("FLAT", "SPECIFIED_DUE_DATE", "5.00", false, "MANAGEMENT_FEE", "USD");
        savings.put("chargeAppliesTo", "SAVINGS");
        assertThat(error(HttpMethod.POST, "/api/v1/charges", savings, 400)).isEqualTo("CATEGORY_ONLY_FOR_LOAN_CHARGES");
        assertThat(error(HttpMethod.POST, "/api/v1/charge-caps", ruleBody("COMMITMENT_FEE", "LOCAL", "1", 3,
                today().plusDays(400).toString(), null, "x"), 400)).isEqualTo("GRACE_DAYS_ONLY_FOR_PENAL_CHARGE");
        assertThat(error(HttpMethod.POST, "/api/v1/charge-caps", ruleBody("PENAL_CHARGE", "LOCAL", "1", 3,
                today().minusDays(1).toString(), null, "x"), 400)).isEqualTo("INVALID_DATES");
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    static LocalDate today() {
        return BankTime.today();
    }

    JsonNode rule(String category, String scope) throws Exception {
        for (JsonNode r : ok(HttpMethod.GET, "/api/v1/charge-caps?date=" + today(), null)) {
            if (r.get("category").asText().equals(category) && r.get("currencyScope").asText().equals(scope)) return r;
        }
        throw new IllegalStateException("no " + category + " " + scope + " rule in force");
    }

    static Map<String, Object> ruleBody(String category, String scope, String percent, Integer grace, String from,
                                        String to, String source) {
        return body("category", category, "currencyScope", scope, "maxPercent", new BigDecimal(percent),
                "graceDays", grace, "effectiveFrom", from, "effectiveTo", to, "source", source);
    }

    UUID approved(UUID product, UUID account, String principal) {
        UUID loan = loanService.applyForLoan(new LoanApplicationRequest(
                DEMO_CUSTOMER, product, account, new BigDecimal(principal), 12, "l4-it")).id();
        loanService.approveLoan(loan, "it");
        return loan;
    }

    UUID disbursed(UUID product, UUID account, String principal) {
        UUID loan = approved(product, account, principal);
        loanService.disburseLoan(loan);
        return loan;
    }

    void moveFirstDueDate(UUID loan, LocalDate due) {
        jdbc.update("UPDATE loan_repayment_schedule SET due_date = ? WHERE loan_id = ? AND installment_no = 1", due, loan);
    }

    BigDecimal unpaidFirst(UUID loan) {
        return jdbc.queryForObject("""
                SELECT principal_due - principal_paid + interest_due - interest_paid - interest_waived + fees_due - fees_paid
                FROM loan_repayment_schedule WHERE loan_id = ? AND installment_no = 1""", BigDecimal.class, loan);
    }

    UUID definition(String calculation, String timeType, String amount, boolean penalty, String category) throws Exception {
        return definition(calculation, timeType, amount, penalty, category, "USD");
    }

    UUID definition(String calculation, String timeType, String amount, boolean penalty, String category,
                    String currency) throws Exception {
        return UUID.fromString(ok(HttpMethod.POST, "/api/v1/charges",
                definitionBody(calculation, timeType, amount, penalty, category, currency)).get("id").asText());
    }

    static Map<String, Object> definitionBody(String calculation, String timeType, String amount, boolean penalty,
                                              String category, String currency) {
        return body("name", "L4 " + UUID.randomUUID().toString().substring(0, 6), "currencyCode", currency,
                "chargeAppliesTo", "LOAN", "chargeTimeType", timeType, "chargeCalculation", calculation,
                "amount", new BigDecimal(amount), "penalty", penalty, "active", true, "regulatoryCategory", category);
    }

    JsonNode addCharge(UUID loan, UUID def, LocalDate dueDate) throws Exception {
        return ok(HttpMethod.POST, "/api/v1/loans/" + loan + "/charges",
                body("chargeDefinitionId", def, "dueDate", dueDate == null ? null : dueDate.toString()));
    }

    UUID account(String currency, UUID product) {
        UUID account = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', 100000.00, ?, DATE '2025-01-01', 'l4-it')""",
                account, "L4-SAV-" + account.toString().substring(0, 6), DEMO_CUSTOMER, product, currency);
        return account;
    }

    JsonNode ok(HttpMethod method, String path, Object body) throws Exception {
        ResponseEntity<String> r = send(method, path, body);
        assertThat(r.getStatusCode().is2xxSuccessful()).as(method + " " + path + " " + r.getBody()).isTrue();
        return json.readTree(r.getBody()).get("data");
    }

    String error(HttpMethod method, String path, Object body, int status) throws Exception {
        ResponseEntity<String> r = send(method, path, body);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(status);
        return json.readTree(r.getBody()).get("errors").get(0).get("code").asText();
    }

    ResponseEntity<String> send(HttpMethod method, String path, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(path, method, new HttpEntity<>(body, headers), String.class);
    }

    static Map<String, Object> body(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) m.put((String) pairs[i], pairs[i + 1]);
        return m;
    }
}
