package com.cba.integration;

import com.cba.account.AccountService;
import com.cba.account.AccountType;
import com.cba.account.dto.OpenAccountRequest;
import com.cba.account.term.DepositAccountTerm;
import com.cba.account.term.TermDepositService;
import com.cba.cob.CobJobDefinition;
import com.cba.common.exception.CbaException;
import com.cba.product.LockInFrequencyType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * GL posting PR 3b (plan {@code docs/plans/2026-12-21-gl-pr3-term-deposits.md}): a term deposit at maturity.
 * Commit A pins today's behaviour — a deposit past its maturity date stays ACTIVE and locked, and its accrued
 * interest is never paid to the customer.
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
    @Autowired @Qualifier("interestAccrualBatchJob") Job interestJob;

    @Test
    @DisplayName("today: past maturity the deposit stays ACTIVE and locked; its interest is owed but never paid")
    void nothingHappensAtMaturity() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID fd = runningDeposit(customer, savings, DepositAccountTerm.MaturityInstruction.HOLD, null);

        jobLauncher.run(interestJob, CobJobDefinition.parameters(MATURITY.plusDays(1)));

        assertThat(termStatus(fd)).isEqualTo("ACTIVE");
        assertThat(accrued(fd)).as("a full year at 5 %").isEqualByComparingTo("250.0000");
        assertThat(balance(fd)).as("the customer never receives it").isEqualByComparingTo("5000.00");
        assertThatThrownBy(() -> accountService.withdraw(fd, new BigDecimal("1.00"), "after maturity", "it"))
                .isInstanceOfSatisfying(CbaException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("TERM_DEPOSIT_LOCKED"));
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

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
                SELECT status FROM deposit_account_terms WHERE account_id = ? ORDER BY created_at DESC LIMIT 1""",
                String.class, account);
    }

    BigDecimal accrued(UUID account) {
        return jdbc.queryForObject("""
                SELECT interest_accrued FROM deposit_account_terms WHERE account_id = ? ORDER BY created_at LIMIT 1""",
                BigDecimal.class, account);
    }

    BigDecimal balance(UUID account) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class, account);
    }
}
