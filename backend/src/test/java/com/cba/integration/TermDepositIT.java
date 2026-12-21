package com.cba.integration;

import com.cba.account.AccountService;
import com.cba.cob.CobJobDefinition;
import com.cba.common.time.BankTime;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * GL posting PR 3a — term deposits on the deposit-account engine (plan docs/plans/2026-12-21-gl-pr3-term-deposits.md).
 *
 * <p>Commit A: how a FIXED_DEPOSIT account behaves before 3a — a savings account with another label.
 */
@DisplayName("PR 3a — term deposits: before")
class TermDepositIT extends AbstractIntegrationTest {

    /** Demo "12-Month Fixed Deposit" (USD, 5 %, minimum balance 1000). */
    static final UUID USD_FD_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000003");
    static final UUID USD_SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired AccountService accountService;
    @Autowired com.cba.payment.PaymentService paymentService;
    @Autowired JobLauncher jobLauncher;
    @Autowired @Qualifier("interestAccrualBatchJob") Job interestJob;

    Boolean savedLockinEnabled;
    Boolean savedLockinValue;

    @BeforeEach
    void saveLockinSetting() {
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT is_enabled, boolean_value FROM global_configurations WHERE name = 'enforce-lockin-period-withdrawal'");
        savedLockinEnabled = (Boolean) row.get("is_enabled");
        savedLockinValue = (Boolean) row.get("boolean_value");
    }

    @AfterEach
    void restoreLockinSetting() {
        jdbc.update("UPDATE global_configurations SET is_enabled = ?, boolean_value = ? "
                + "WHERE name = 'enforce-lockin-period-withdrawal'", savedLockinEnabled, savedLockinValue);
    }

    @Test
    @DisplayName("a fixed deposit opens with no term, is credited interest every night on 2001, and can be transferred out of")
    void fixedDepositIsASavingsAccount() throws Exception {
        UUID customer = activeCustomer();
        UUID fd = open(customer, USD_FD_PRODUCT, "FIXED_DEPOSIT", Map.of());
        command(fd, "approve");
        command(fd, "activate");
        accountService.deposit(fd, new BigDecimal("5000.00"), "funding", "it");

        assertThat(gl("2002")).as("no time-deposit GL").isNull();
        assertThat(gl("2003")).as("no interest-payable GL").isNull();

        jobLauncher.run(interestJob, CobJobDefinition.parameters(BankTime.today()));

        assertThat(balance(fd)).as("interest credited to the balance").isGreaterThan(new BigDecimal("5000.00"));
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM journal_entries je JOIN gl_accounts g ON g.id = je.gl_account_id
                WHERE je.entity_id = ? AND g.gl_code = '2001' AND je.entry_type = 'CREDIT'
                  AND je.description LIKE 'Daily interest accrual%'""", Integer.class, fd))
                .as("interest posted CR 2001 Customer Deposits").isEqualTo(1);

        UUID savings = open(customer, USD_SAVINGS_PRODUCT, "SAVINGS", Map.of());
        command(savings, "approve");
        command(savings, "activate");
        // PaymentController reads the caller from a JWT, which the test profile's auth bypass doesn't have
        // (500 there) — the service is the path under test.
        assertThat(errorOf(() -> paymentService.transfer(transfer(fd, savings, "100.00"), "it")))
                .as("money leaves the deposit before any maturity").isNull();
    }

    @Test
    @DisplayName("a transfer ignores the product's lock-in, though a withdrawal respects it")
    void transferIgnoresLockin() throws Exception {
        jdbc.update("UPDATE global_configurations SET is_enabled = TRUE, boolean_value = TRUE "
                + "WHERE name = 'enforce-lockin-period-withdrawal'");
        UUID customer = activeCustomer();
        UUID lockedProduct = lockinProduct();
        UUID locked = open(customer, lockedProduct, "SAVINGS", Map.of());
        command(locked, "approve");
        command(locked, "activate");
        accountService.deposit(locked, new BigDecimal("500.00"), "funding", "it");
        UUID savings = open(customer, USD_SAVINGS_PRODUCT, "SAVINGS", Map.of());
        command(savings, "approve");
        command(savings, "activate");

        assertThat(errorOf(() -> accountService.withdraw(locked, new BigDecimal("10.00"), "w", "it")))
                .isEqualTo("ACCOUNT_IN_LOCKIN_PERIOD");
        assertThat(errorOf(() -> paymentService.transfer(transfer(locked, savings, "10.00"), "it")))
                .as("the transfer skips the lock-in").isNull();
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    UUID open(UUID customer, UUID product, String type, Map<String, Object> extra) throws Exception {
        Map<String, Object> b = body("customerId", customer, "productId", product, "accountType", type);
        b.putAll(extra);
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/accounts", b);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isIn(200, 201);
        return UUID.fromString(json.readTree(r.getBody()).get("data").get("id").asText());
    }

    JsonNode command(UUID account, String command) throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/accounts/" + account + "?command=" + command, null);
        assertThat(r.getStatusCode().value()).as(command + " " + r.getBody()).isEqualTo(200);
        return json.readTree(r.getBody()).get("data");
    }

    UUID lockinProduct() throws Exception {
        String shortName = "L" + UUID.randomUUID().toString().substring(0, 3).toUpperCase();
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/deposit-products", body(
                "name", "Lock-in savings " + shortName, "shortName", shortName, "accountType", "SAVINGS",
                "currencyCode", "USD", "interestRate", 1, "lockinPeriodFrequency", 1, "lockinPeriodFrequencyType", "YEARS"));
        assertThat(r.getStatusCode().value()).as(r.getBody()).isIn(200, 201);
        return UUID.fromString(json.readTree(r.getBody()).get("data").get("id").asText());
    }

    static com.cba.payment.dto.TransferRequest transfer(UUID from, UUID to, String amount) {
        return new com.cba.payment.dto.TransferRequest(from, to, new BigDecimal(amount), "it", null);
    }

    String errorOf(Runnable call) {
        try {
            call.run();
            return null;
        } catch (com.cba.common.exception.CbaException e) {
            return e.getErrorCode();
        }
    }

    UUID gl(String code) {
        return jdbc.query("SELECT id FROM gl_accounts WHERE gl_code = ?",
                rs -> rs.next() ? (UUID) rs.getObject(1) : null, code);
    }

    BigDecimal balance(UUID account) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class, account);
    }

    UUID activeCustomer() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted,
                                       email_encrypted, phone_encrypted, date_of_birth, kyc_status, created_by)
                VALUES (?, ?, 'DEMO_ENC:Term', 'DEMO_ENC:Deposit', 'DEMO_ENC:td@example.com',
                        'DEMO_ENC:+234 000 000 0003', DATE '1990-01-01', 'ACTIVE', 'pr3a-it')""",
                id, "TD-" + id.toString().substring(0, 8));
        return id;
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
