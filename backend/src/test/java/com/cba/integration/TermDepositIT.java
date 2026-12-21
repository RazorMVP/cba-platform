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
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * GL posting PR 3a — term deposits on the deposit-account engine (plan docs/plans/2026-12-21-gl-pr3-term-deposits.md).
 *
 * <p>Commit A pinned the old behaviour: a FIXED_DEPOSIT account opened with no term, was credited savings interest
 * every night on 2001, could be transferred out of, and transfers skipped lock-in. Now: a term deposit opens with
 * an amount and term within its product's ranges, is funded once at activation, takes no money in or out while the
 * term runs, accrues interest daily to Interest Payable (2003) instead of the balance, sits in Time Deposits (2002),
 * and doesn't go dormant; transfers respect lock-in.
 */
@DisplayName("PR 3a — term deposits: the term exists and money stays put")
class TermDepositIT extends AbstractIntegrationTest {

    /** Demo "12-Month Fixed Deposit": USD, 5 %, ACTUAL days, term exactly 12 months, minimum deposit 1000 (V77). */
    static final UUID USD_FD_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000003");
    static final UUID USD_SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired AccountService accountService;
    @Autowired com.cba.payment.PaymentService paymentService;
    @Autowired JobLauncher jobLauncher;
    @Autowired @Qualifier("interestAccrualBatchJob") Job interestJob;
    @Autowired @Qualifier("dormancyClassificationBatchJob") Job dormancyJob;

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
    @DisplayName("opening: the product's ranges, a maturity instruction, the product's own account type")
    void openingRules() throws Exception {
        UUID customer = activeCustomer();
        assertThat(openError(customer, USD_FD_PRODUCT, "FIXED_DEPOSIT", Map.of())).isEqualTo("AMOUNT_OUT_OF_RANGE");
        assertThat(openError(customer, USD_FD_PRODUCT, "SAVINGS", Map.of())).isEqualTo("ACCOUNT_TYPE_MISMATCH");
        assertThat(openError(customer, USD_SAVINGS_PRODUCT, "FIXED_DEPOSIT", term("5000", 12)))
                .as("a savings product can't open a term deposit").isEqualTo("ACCOUNT_TYPE_MISMATCH");
        assertThat(openError(customer, USD_FD_PRODUCT, "FIXED_DEPOSIT", term("999", 12))).isEqualTo("AMOUNT_OUT_OF_RANGE");
        assertThat(openError(customer, USD_FD_PRODUCT, "FIXED_DEPOSIT", term("5000", 6))).isEqualTo("TERM_OUT_OF_RANGE");
        Map<String, Object> noInstruction = new LinkedHashMap<>(term("5000", 12));
        noInstruction.remove("maturityInstruction");
        assertThat(openError(customer, USD_FD_PRODUCT, "FIXED_DEPOSIT", noInstruction)).isEqualTo("MATURITY_INSTRUCTION_REQUIRED");
        Map<String, Object> transferNoTarget = new LinkedHashMap<>(term("5000", 12));
        transferNoTarget.put("maturityInstruction", "TRANSFER_TO_SAVINGS");
        assertThat(openError(customer, USD_FD_PRODUCT, "FIXED_DEPOSIT", transferNoTarget)).isEqualTo("MATURITY_TARGET_REQUIRED");

        JsonNode opened = openJson(customer, USD_FD_PRODUCT, "FIXED_DEPOSIT", term("5000", 12));
        assertThat(opened.get("term").get("status").asText()).isEqualTo("PENDING");
        assertThat(opened.get("term").get("principal").decimalValue()).isEqualByComparingTo("5000");
        assertThat(opened.get("term").get("bookedRate").decimalValue()).isEqualByComparingTo("5.00");
        assertThat(opened.get("term").get("startDate").isNull()).as("no start until funded").isTrue();
    }

    @Test
    @DisplayName("activation funds the deposit once from the customer's own account; the balance sits in 2002")
    void fundedActivation() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = activeSavings(customer, "10000.00");
        UUID fd = openTermDeposit(customer);

        assertThat(commandError(fd, "activate", null)).isEqualTo("FUNDING_REQUIRED");
        assertThat(commandError(fd, "activate", body("fundingAccountId", savings, "tellerSessionId", UUID.randomUUID())))
                .as("exactly one source").isEqualTo("FUNDING_REQUIRED");
        UUID otherCustomersAccount = activeSavings(activeCustomer(), "10000.00");
        assertThat(commandError(fd, "activate", body("fundingAccountId", otherCustomersAccount)))
                .isEqualTo("FUNDING_ACCOUNT_NOT_OWN");

        JsonNode active = command(fd, "activate", body("fundingAccountId", savings));
        LocalDate today = BankTime.today();
        assertThat(active.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(active.get("balance").decimalValue()).isEqualByComparingTo("5000");
        assertThat(active.get("term").get("status").asText()).isEqualTo("ACTIVE");
        assertThat(active.get("term").get("startDate").asText()).isEqualTo(today.toString());
        assertThat(active.get("term").get("maturityDate").asText()).isEqualTo(today.plusMonths(12).toString());
        assertThat(balance(savings)).isEqualByComparingTo("5000.00");
        assertThat(glNet(fd, "2002")).as("the deposit is a time deposit (credit 5000)").isEqualByComparingTo("-5000");
        assertThat(glNet(fd, "2001")).as("the funding journal takes the 5000 out of savings control (debit)")
                .isEqualByComparingTo("5000");
    }

    @Test
    @DisplayName("while the term runs no money moves in or out, by any path; savings interest commands are refused")
    void lockedWhileRunning() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = activeSavings(customer, "10000.00");
        UUID fd = openTermDeposit(customer);
        command(fd, "activate", body("fundingAccountId", savings));

        assertThat(errorOf(() -> accountService.deposit(fd, BigDecimal.TEN, "d", "it"))).isEqualTo("TERM_DEPOSIT_LOCKED");
        assertThat(errorOf(() -> accountService.withdraw(fd, BigDecimal.TEN, "w", "it"))).isEqualTo("TERM_DEPOSIT_LOCKED");
        assertThat(errorOf(() -> paymentService.transfer(transfer(fd, savings, "10.00"), "it"))).isEqualTo("TERM_DEPOSIT_LOCKED");
        assertThat(errorOf(() -> paymentService.transfer(transfer(savings, fd, "10.00"), "it"))).isEqualTo("TERM_DEPOSIT_LOCKED");
        assertThat(accountService.cardFunds(fd).reason()).isEqualTo("TERM_DEPOSIT_LOCKED");
        assertThat(errorOf(() -> accountService.postInterest(fd))).isEqualTo("TERM_DEPOSIT_INTEREST");
        assertThat(balance(fd)).isEqualByComparingTo("5000.00");
        assertThat(balance(savings)).isEqualByComparingTo("5000.00");
    }

    @Test
    @DisplayName("nightly: interest accrues to 2003 at the booked rate, the balance doesn't move, a rerun posts nothing")
    void nightlyAccrual() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = activeSavings(customer, "10000.00");
        UUID fd = openTermDeposit(customer);
        command(fd, "activate", body("fundingAccountId", savings));
        // Fixed dates so the figures don't depend on the day the test runs: a 2026 term (365 days in the year).
        jdbc.update("UPDATE deposit_account_terms SET start_date = DATE '2026-03-01', maturity_date = DATE '2027-03-01', "
                + "interest_accrued_through = DATE '2026-03-01' WHERE account_id = ?", fd);
        // A product rate change after opening must not reprice the deposit.
        jdbc.update("UPDATE deposit_products SET interest_rate = 9 WHERE id = ?", USD_FD_PRODUCT);
        try {
            jobLauncher.run(interestJob, CobJobDefinition.parameters(LocalDate.of(2026, 3, 11)));
        } finally {
            jdbc.update("UPDATE deposit_products SET interest_rate = 5 WHERE id = ?", USD_FD_PRODUCT);
        }

        // 5000 × 5 % × 10 / 365 = 6.84931…
        assertThat(accrued(fd)).isEqualByComparingTo("6.8493");
        assertThat(balance(fd)).as("owed, not credited").isEqualByComparingTo("5000.00");
        assertThat(glNet(fd, "2003")).isEqualByComparingTo("-6.8493");
        assertThat(glNet(fd, "5002")).isEqualByComparingTo("6.8493");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM transactions WHERE account_id = ? AND transaction_type = 'INTEREST_CREDIT'",
                Integer.class, fd)).as("no savings interest on a term deposit").isZero();

        jobLauncher.run(interestJob, CobJobDefinition.parameters(LocalDate.of(2026, 3, 11)));
        assertThat(glNet(fd, "2003")).as("a rerun posts nothing").isEqualByComparingTo("-6.8493");

        jobLauncher.run(interestJob, CobJobDefinition.parameters(LocalDate.of(2026, 3, 12)));
        // 11 days: 7.53424… — the second night posts only the difference.
        assertThat(accrued(fd)).isEqualByComparingTo("7.5342");
        assertThat(glNet(fd, "2003")).isEqualByComparingTo("-7.5342");

        JsonNode opening = getJson("/api/v1/journalentries/opening-balances?scope=DEPOSITS").get("lines");
        int checked = 0;
        for (JsonNode line : opening) {
            String code = line.get("glCode").asText();
            if (code.equals("2002") || code.equals("2003")) {
                assertThat(line.get("openingAmount").decimalValue()).as(code + " " + line.get("currency").asText()
                        + " reconciles with the sub-ledger").isEqualByComparingTo("0");
                checked++;
            }
        }
        assertThat(checked).as("both control accounts are reconciled").isGreaterThanOrEqualTo(2);
    }

    @Test
    @DisplayName("dormancy skips a running term deposit")
    void notDormant() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = activeSavings(customer, "10000.00");
        UUID fd = openTermDeposit(customer);
        command(fd, "activate", body("fundingAccountId", savings));
        UUID idle = activeSavings(customer, "0.00");
        jdbc.update("UPDATE accounts SET opened_date = DATE '2020-01-01', last_transaction_date = NULL WHERE id IN (?, ?)", fd, idle);

        jobLauncher.run(dormancyJob, CobJobDefinition.parameters(LocalDate.of(2020, 6, 1)));

        assertThat(status(idle)).as("the control account does go dormant").isEqualTo("DORMANT");
        assertThat(status(fd)).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("a transfer respects the product's lock-in, as a withdrawal does")
    void transferRespectsLockin() throws Exception {
        jdbc.update("UPDATE global_configurations SET is_enabled = TRUE, boolean_value = TRUE "
                + "WHERE name = 'enforce-lockin-period-withdrawal'");
        UUID customer = activeCustomer();
        UUID locked = open(customer, lockinProduct(), "SAVINGS", Map.of());
        command(locked, "approve", null);
        command(locked, "activate", null);
        accountService.deposit(locked, new BigDecimal("500.00"), "funding", "it");
        UUID savings = activeSavings(customer, "0.00");

        assertThat(errorOf(() -> accountService.withdraw(locked, new BigDecimal("10.00"), "w", "it")))
                .isEqualTo("ACCOUNT_IN_LOCKIN_PERIOD");
        assertThat(errorOf(() -> paymentService.transfer(transfer(locked, savings, "10.00"), "it")))
                .isEqualTo("ACCOUNT_IN_LOCKIN_PERIOD");
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    static Map<String, Object> term(String amount, int months) {
        return body("depositAmount", new BigDecimal(amount), "depositPeriod", months, "depositPeriodType", "MONTHS",
                "maturityInstruction", "HOLD");
    }

    UUID openTermDeposit(UUID customer) throws Exception {
        UUID fd = UUID.fromString(openJson(customer, USD_FD_PRODUCT, "FIXED_DEPOSIT", term("5000", 12)).get("id").asText());
        command(fd, "approve", null);
        return fd;
    }

    UUID activeSavings(UUID customer, String balance) throws Exception {
        UUID id = open(customer, USD_SAVINGS_PRODUCT, "SAVINGS", Map.of());
        command(id, "approve", null);
        command(id, "activate", null);
        if (new BigDecimal(balance).signum() > 0) accountService.deposit(id, new BigDecimal(balance), "funding", "it");
        return id;
    }

    UUID open(UUID customer, UUID product, String type, Map<String, Object> extra) throws Exception {
        return UUID.fromString(openJson(customer, product, type, extra).get("id").asText());
    }

    JsonNode openJson(UUID customer, UUID product, String type, Map<String, Object> extra) throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/accounts", openBody(customer, product, type, extra));
        assertThat(r.getStatusCode().value()).as(r.getBody()).isIn(200, 201);
        return json.readTree(r.getBody()).get("data");
    }

    String openError(UUID customer, UUID product, String type, Map<String, Object> extra) throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/accounts", openBody(customer, product, type, extra));
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(400);
        return json.readTree(r.getBody()).get("errors").get(0).get("code").asText();
    }

    static Map<String, Object> openBody(UUID customer, UUID product, String type, Map<String, Object> extra) {
        Map<String, Object> b = body("customerId", customer, "productId", product, "accountType", type);
        b.putAll(extra);
        return b;
    }

    JsonNode command(UUID account, String command, Object body) throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/accounts/" + account + "?command=" + command, body);
        assertThat(r.getStatusCode().value()).as(command + " " + r.getBody()).isEqualTo(200);
        return json.readTree(r.getBody()).get("data");
    }

    String commandError(UUID account, String command, Object body) throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/accounts/" + account + "?command=" + command, body);
        assertThat(r.getStatusCode().value()).as(command + " " + r.getBody()).isEqualTo(400);
        return json.readTree(r.getBody()).get("errors").get(0).get("code").asText();
    }

    JsonNode getJson(String path) throws Exception {
        ResponseEntity<String> r = send(HttpMethod.GET, path, null);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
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

    /** Debits minus credits on {@code glCode} for journals recorded against {@code account}. */
    BigDecimal glNet(UUID account, String glCode) {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(CASE WHEN je.entry_type = 'DEBIT' THEN je.amount ELSE -je.amount END), 0)
                FROM journal_entries je JOIN gl_accounts g ON g.id = je.gl_account_id
                WHERE je.entity_id = ? AND g.gl_code = ?""", BigDecimal.class, account, glCode);
    }

    BigDecimal accrued(UUID account) {
        return jdbc.queryForObject("SELECT interest_accrued FROM deposit_account_terms WHERE account_id = ?",
                BigDecimal.class, account);
    }

    BigDecimal balance(UUID account) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class, account);
    }

    String status(UUID account) {
        return jdbc.queryForObject("SELECT status FROM accounts WHERE id = ?", String.class, account);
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
