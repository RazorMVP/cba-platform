package com.cba.integration;

import com.cba.account.AccountService;
import com.cba.account.AccountType;
import com.cba.account.dto.OpenAccountRequest;
import com.cba.account.term.DepositAccountTerm;
import com.cba.account.term.TermDepositService;
import com.cba.cob.CobJobDefinition;
import com.cba.common.exception.CbaException;
import com.cba.common.time.BankTime;
import com.cba.product.LockInFrequencyType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * GL posting PR 3b (plan {@code docs/plans/2026-12-21-gl-pr3-term-deposits.md}): a term deposit at maturity. Each
 * test runs the real {@code termDepositMaturityJob} against PostgreSQL on a 12-month USD deposit of 5,000 at 5 %:
 * 250.00 interest, 25.00 withholding tax at the seeded 10 %.
 */
@DisplayName("PR 3b — term deposits at maturity")
class TermMaturityIT extends AbstractIntegrationTest {

    static final UUID USD_FD_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000003");
    static final UUID USD_SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");
    static final LocalDate START = LocalDate.of(2025, 12, 21);
    static final LocalDate MATURITY = LocalDate.of(2026, 12, 21);

    @Autowired AccountService accountService;
    @Autowired TermDepositService termDepositService;
    @Autowired JdbcTemplate jdbc;
    @Autowired JobLauncher jobLauncher;
    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired @Qualifier("termDepositMaturityBatchJob") Job maturityJob;

    @Test
    @DisplayName("HOLD: interest paid net of 10 % withholding tax, account unlocked, 2003 cleared, 2600 owed; rerun does nothing")
    void holdPaysInterestNetOfTax() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID fd = runningDeposit(customer, savings, DepositAccountTerm.MaturityInstruction.HOLD, null);

        assertThat(mature().getStatus()).isEqualTo(BatchStatus.COMPLETED);

        assertThat(termStatus(fd)).isEqualTo("MATURED");
        assertThat(accrued(fd)).as("a full year at 5 %").isEqualByComparingTo("250.0000");
        assertThat(jdbc.queryForObject("SELECT closed_on FROM deposit_account_terms WHERE account_id = ?",
                LocalDate.class, fd)).isEqualTo(MATURITY);
        assertThat(jdbc.queryForObject("SELECT paid_rate = booked_rate FROM deposit_account_terms WHERE account_id = ?",
                Boolean.class, fd)).as("paid at the booked rate").isTrue();
        assertThat(balance(fd)).as("5,000 + 250 − 25").isEqualByComparingTo("5225.00");
        assertThat(txAmount(fd, "TERM_INTEREST_CREDIT")).isEqualByComparingTo("250.00");
        assertThat(txAmount(fd, "WITHHOLDING_TAX")).isEqualByComparingTo("25.00");
        assertThat(glNet(fd, "2003")).as("interest payable accrued then paid").isEqualByComparingTo("0");
        assertThat(glNet(fd, "2600")).as("tax owed to the revenue service").isEqualByComparingTo("-25");
        assertThat(glNet(fd, "2002")).as("the time-deposit ledger holds the balance").isEqualByComparingTo("-5225");
        assertThat(unbalancedJournals(fd)).isZero();

        accountService.withdraw(fd, new BigDecimal("1.00"), "after maturity", "it");
        assertThat(balance(fd)).as("no longer locked").isEqualByComparingTo("5224.00");

        assertThat(mature().getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(txCount(fd, "TERM_INTEREST_CREDIT")).as("a rerun pays nothing twice").isEqualTo(1);
        assertThat(balance(fd)).isEqualByComparingTo("5224.00");
    }

    @Test
    @DisplayName("TRANSFER_TO_SAVINGS: everything goes to the target and the deposit closes at zero")
    void transferClosesTheDeposit() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID fd = runningDeposit(customer, savings, DepositAccountTerm.MaturityInstruction.TRANSFER_TO_SAVINGS, savings);

        mature();

        assertThat(balance(fd)).isEqualByComparingTo("0");
        assertThat(status(fd)).isEqualTo("CLOSED");
        assertThat(balance(savings)).as("10,000 − 5,000 funding + 5,225").isEqualByComparingTo("10225.00");
        assertThat(txAmount(savings, "MATURITY_TRANSFER")).isEqualByComparingTo("5225.00");
        assertThat(glNet(fd, "2002")).as("nothing left in time deposits").isEqualByComparingTo("0");
        assertThat(unbalancedJournals(fd)).isZero();
    }

    @Test
    @DisplayName("RENEW_PRINCIPAL: net interest to the target, a new term on the principal at today's product rate")
    void renewPrincipal() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID fd = runningDeposit(customer, savings, DepositAccountTerm.MaturityInstruction.RENEW_PRINCIPAL, savings);

        mature();

        assertThat(balance(fd)).isEqualByComparingTo("5000.00");
        assertThat(balance(savings)).as("5,000 + 225 net interest").isEqualByComparingTo("5225.00");
        assertThat(status(fd)).isEqualTo("ACTIVE");
        Map<String, Object> next = latestTerm(fd);
        assertThat(next.get("status")).isEqualTo("ACTIVE");
        assertThat((BigDecimal) next.get("principal")).isEqualByComparingTo("5000");
        assertThat(next.get("start_date").toString()).isEqualTo(MATURITY.toString());
        assertThat(next.get("maturity_date").toString()).isEqualTo(MATURITY.plusMonths(12).toString());
        assertThat((BigDecimal) next.get("booked_rate")).isEqualByComparingTo(productRate());
        assertThat(((Number) next.get("renewal_count")).intValue()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM deposit_account_terms WHERE account_id = ? AND status = 'RENEWED'",
                Integer.class, fd)).isEqualTo(1);
        assertThat(error(() -> accountService.withdraw(fd, BigDecimal.ONE, "renewed", "it")))
                .as("the new term locks the money again").isEqualTo("TERM_DEPOSIT_LOCKED");
        assertThat(unbalancedJournals(fd)).isZero();
    }

    @Test
    @DisplayName("RENEW_PRINCIPAL_AND_INTEREST: the new term's principal includes the net interest")
    void renewPrincipalAndInterest() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID fd = runningDeposit(customer, savings, DepositAccountTerm.MaturityInstruction.RENEW_PRINCIPAL_AND_INTEREST, null);

        mature();

        assertThat(balance(fd)).isEqualByComparingTo("5225.00");
        assertThat(balance(savings)).isEqualByComparingTo("5000.00");
        assertThat((BigDecimal) latestTerm(fd).get("principal")).isEqualByComparingTo("5225");
        assertThat(latestTerm(fd).get("status")).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("an exempt customer keeps the gross interest; nothing goes to 2600")
    void exemptCustomer() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID fd = runningDeposit(customer, savings, DepositAccountTerm.MaturityInstruction.HOLD, null);
        ResponseEntity<String> exempt = send(HttpMethod.PUT, "/api/v1/customers/" + customer + "/withholding-tax-exemption",
                Map.of("exempt", true));
        assertThat(exempt.getStatusCode().value()).isEqualTo(200);
        assertThat(json.readTree(exempt.getBody()).get("data").get("withholdingTaxExempt").asBoolean()).isTrue();

        mature();

        assertThat(balance(fd)).isEqualByComparingTo("5250.00");
        assertThat(txCount(fd, "WITHHOLDING_TAX")).isZero();
        assertThat(glNet(fd, "2600")).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("an instruction that can't be carried out leaves the money held, and the audit says why")
    void fallbackToHold() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10100.00");
        UUID transfer = runningDeposit(customer, savings, DepositAccountTerm.MaturityInstruction.TRANSFER_TO_SAVINGS, savings);
        UUID renew = runningDeposit(customer, savings, DepositAccountTerm.MaturityInstruction.RENEW_PRINCIPAL_AND_INTEREST, null);
        jdbc.update("UPDATE accounts SET status = 'FROZEN' WHERE id = ?", savings);
        jdbc.update("UPDATE deposit_products SET active = FALSE WHERE id = ?", USD_FD_PRODUCT);
        try {
            assertThat(mature().getStatus()).as("a fallback is not a failure").isEqualTo(BatchStatus.COMPLETED);
        } finally {
            jdbc.update("UPDATE deposit_products SET active = TRUE WHERE id = ?", USD_FD_PRODUCT);
        }

        for (UUID fd : new UUID[] {transfer, renew}) {
            assertThat(termStatus(fd)).isEqualTo("MATURED");
            assertThat(status(fd)).isEqualTo("ACTIVE");
            assertThat(balance(fd)).isEqualByComparingTo("5225.00");
        }
        assertThat(fallbackReason(transfer)).isEqualTo("MATURITY_TARGET_NOT_ACTIVE");
        assertThat(fallbackReason(renew)).isEqualTo("PRODUCT_INACTIVE");
        assertThat(balance(savings)).as("nothing reached the frozen target").isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("a frozen deposit matures and is paid its interest, but nothing leaves it and it stays FROZEN")
    void frozenDepositIsHeld() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID fd = runningDeposit(customer, savings, DepositAccountTerm.MaturityInstruction.TRANSFER_TO_SAVINGS, savings);
        jdbc.update("UPDATE accounts SET status = 'FROZEN' WHERE id = ?", fd);

        assertThat(mature().getStatus()).isEqualTo(BatchStatus.COMPLETED);

        assertThat(status(fd)).as("the maturity run never lifts or overwrites a freeze").isEqualTo("FROZEN");
        assertThat(termStatus(fd)).isEqualTo("MATURED");
        assertThat(balance(fd)).isEqualByComparingTo("5225.00");
        assertThat(balance(savings)).as("nothing paid out").isEqualByComparingTo("5000.00");
        assertThat(fallbackReason(fd)).isEqualTo("ACCOUNT_NOT_ACTIVE");
    }

    @Test
    @DisplayName("a frozen deposit's maturity instruction can't be changed")
    void frozenInstructionLocked() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID fd = runningDeposit(customer, savings, DepositAccountTerm.MaturityInstruction.HOLD, null);
        jdbc.update("UPDATE deposit_account_terms SET maturity_date = ? WHERE account_id = ?",
                BankTime.today().plusDays(10), fd);
        jdbc.update("UPDATE accounts SET status = 'FROZEN' WHERE id = ?", fd);

        ResponseEntity<String> refused = send(HttpMethod.PUT, "/api/v1/accounts/" + fd + "/term/maturity-instruction",
                body("maturityInstruction", "TRANSFER_TO_SAVINGS", "maturityTargetAccountId", savings));
        assertThat(refused.getStatusCode().value()).isEqualTo(409);
        assertThat(errorCode(refused)).isEqualTo("ACCOUNT_NOT_ACTIVE");
    }

    @Test
    @DisplayName("the maturity instruction can be changed up to the day before maturity, under the opening rules")
    void changeInstruction() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID fd = runningDeposit(customer, savings, DepositAccountTerm.MaturityInstruction.HOLD, null);
        jdbc.update("UPDATE deposit_account_terms SET maturity_date = ? WHERE account_id = ?",
                BankTime.today().plusDays(10), fd);
        String path = "/api/v1/accounts/" + fd + "/term/maturity-instruction";

        assertThat(errorCode(send(HttpMethod.PUT, path, Map.of("maturityInstruction", "TRANSFER_TO_SAVINGS"))))
                .isEqualTo("MATURITY_TARGET_REQUIRED");
        UUID otherCustomer = savings(activeCustomer(), "1.00");
        assertThat(errorCode(send(HttpMethod.PUT, path, body("maturityInstruction", "TRANSFER_TO_SAVINGS",
                "maturityTargetAccountId", otherCustomer)))).isEqualTo("INVALID_MATURITY_TARGET");

        ResponseEntity<String> ok = send(HttpMethod.PUT, path, body("maturityInstruction", "TRANSFER_TO_SAVINGS",
                "maturityTargetAccountId", savings));
        assertThat(ok.getStatusCode().value()).isEqualTo(200);
        JsonNode term = json.readTree(ok.getBody()).get("data").get("term");
        assertThat(term.get("maturityInstruction").asText()).isEqualTo("TRANSFER_TO_SAVINGS");
        assertThat(term.get("maturityTargetAccountId").asText()).isEqualTo(savings.toString());

        jdbc.update("UPDATE deposit_account_terms SET maturity_date = ? WHERE account_id = ?", BankTime.today(), fd);
        ResponseEntity<String> late = send(HttpMethod.PUT, path, Map.of("maturityInstruction", "HOLD"));
        assertThat(late.getStatusCode().value()).isEqualTo(409);
        assertThat(errorCode(late)).isEqualTo("MATURITY_INSTRUCTION_LOCKED");

        assertThat(errorCode(send(HttpMethod.PUT, "/api/v1/accounts/" + savings + "/term/maturity-instruction",
                Map.of("maturityInstruction", "HOLD")))).isEqualTo("NOT_A_TERM_DEPOSIT");
    }

    @Test
    @DisplayName("RENEW_PRINCIPAL needs a target: the net interest has to go somewhere the customer can use")
    void renewPrincipalNeedsTarget() {
        UUID customer = activeCustomer();
        assertThatThrownBy(() -> accountService.openAccount(new OpenAccountRequest(customer, USD_FD_PRODUCT,
                AccountType.FIXED_DEPOSIT, null, new BigDecimal("5000.00"), 12, LockInFrequencyType.MONTHS,
                DepositAccountTerm.MaturityInstruction.RENEW_PRINCIPAL, null)))
                .isInstanceOfSatisfying(CbaException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("MATURITY_TARGET_REQUIRED"));
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    JobExecution mature() throws Exception {
        return jobLauncher.run(maturityJob, CobJobDefinition.parameters(MATURITY));
    }

    /** A funded 12-month USD deposit of 5,000 at 5 %, moved back so it runs {@link #START} → {@link #MATURITY}. */
    UUID runningDeposit(UUID customer, UUID funding, DepositAccountTerm.MaturityInstruction instruction, UUID target) {
        UUID fd = accountService.openAccount(new OpenAccountRequest(customer, USD_FD_PRODUCT, AccountType.FIXED_DEPOSIT,
                null, new BigDecimal("5000.00"), 12, LockInFrequencyType.MONTHS, instruction, target)).id();
        accountService.approveAccount(fd);
        termDepositService.activate(fd, new TermDepositService.ActivateRequest(funding, null), "it");
        jdbc.update("""
                UPDATE deposit_account_terms SET start_date = ?, maturity_date = ?, interest_accrued_through = ?,
                       interest_accrued = 0 WHERE account_id = ?""", START, MATURITY, START, fd);
        return fd;
    }

    UUID activeCustomer() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted,
                                       email_encrypted, phone_encrypted, date_of_birth, kyc_status, created_by)
                VALUES (?, ?, 'DEMO_ENC:Term', 'DEMO_ENC:Maturity', 'DEMO_ENC:tm@example.com',
                        'DEMO_ENC:+234 000 000 0005', DATE '1990-01-01', 'ACTIVE', 'pr3b-it')""",
                id, "TM-" + id.toString().substring(0, 8));
        return id;
    }

    UUID savings(UUID customer, String balance) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', ?, 'USD', DATE '2025-01-01', 'pr3b-it')""",
                id, "TM-SAV-" + id.toString().substring(0, 6), customer, USD_SAVINGS_PRODUCT, new BigDecimal(balance));
        return id;
    }

    String termStatus(UUID account) {
        return jdbc.queryForObject("""
                SELECT status FROM deposit_account_terms WHERE account_id = ? ORDER BY created_at LIMIT 1""",
                String.class, account);
    }

    Map<String, Object> latestTerm(UUID account) {
        return jdbc.queryForMap("""
                SELECT * FROM deposit_account_terms WHERE account_id = ? ORDER BY renewal_count DESC LIMIT 1""", account);
    }

    BigDecimal accrued(UUID account) {
        return jdbc.queryForObject("""
                SELECT interest_accrued FROM deposit_account_terms WHERE account_id = ? ORDER BY created_at LIMIT 1""",
                BigDecimal.class, account);
    }

    BigDecimal productRate() {
        return jdbc.queryForObject("SELECT interest_rate FROM deposit_products WHERE id = ?", BigDecimal.class, USD_FD_PRODUCT);
    }

    BigDecimal balance(UUID account) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class, account);
    }

    String status(UUID account) {
        return jdbc.queryForObject("SELECT status FROM accounts WHERE id = ?", String.class, account);
    }

    BigDecimal txAmount(UUID account, String type) {
        return jdbc.queryForObject("SELECT SUM(amount) FROM transactions WHERE account_id = ? AND transaction_type = ?",
                BigDecimal.class, account, type);
    }

    int txCount(UUID account, String type) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE account_id = ? AND transaction_type = ?",
                Integer.class, account, type);
    }

    /** Debits minus credits on {@code glCode} for journals recorded against {@code account}. */
    BigDecimal glNet(UUID account, String glCode) {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(CASE WHEN je.entry_type = 'DEBIT' THEN je.amount ELSE -je.amount END), 0)
                FROM journal_entries je JOIN gl_accounts g ON g.id = je.gl_account_id
                WHERE je.entity_id = ? AND g.gl_code = ?""", BigDecimal.class, account, glCode);
    }

    /** Journals recorded against {@code account} whose debits and credits differ. */
    int unbalancedJournals(UUID account) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM (
                    SELECT transaction_id FROM journal_entries WHERE entity_id = ? GROUP BY transaction_id
                    HAVING SUM(CASE WHEN entry_type = 'DEBIT' THEN amount ELSE -amount END) <> 0) unbalanced""",
                Integer.class, account);
    }

    String fallbackReason(UUID account) {
        return jdbc.queryForObject("""
                SELECT new_values::jsonb ->> 'fallbackReason' FROM audit_log
                WHERE entity_id = ? AND action = 'TERM_MATURED' ORDER BY changed_at DESC LIMIT 1""",
                String.class, account.toString());
    }

    static String error(Runnable call) {
        try {
            call.run();
            return null;
        } catch (CbaException e) {
            return e.getErrorCode();
        }
    }

    String errorCode(ResponseEntity<String> response) throws Exception {
        return json.readTree(response.getBody()).get("errors").get(0).get("code").asText();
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
