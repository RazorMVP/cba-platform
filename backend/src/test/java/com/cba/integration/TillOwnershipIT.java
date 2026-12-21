package com.cba.integration;

import com.cba.account.AccountService;
import com.cba.account.AccountType;
import com.cba.account.dto.OpenAccountRequest;
import com.cba.account.term.DepositAccountTerm;
import com.cba.account.term.TermDepositService;
import com.cba.loan.LoanService;
import com.cba.loan.dto.LoanApplicationRequest;
import com.cba.loan.dto.LoanRepaymentRequest;
import com.cba.loan.dto.LoanResponse;
import com.cba.product.LockInFrequencyType;
import com.cba.teller.CashTransactionType;
import com.cba.teller.TellerService;
import com.cba.teller.dto.CashTransactionRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T.2 (plan {@code docs/plans/2026-12-21-t2-till-ownership.md}): who may put cash through a till session.
 * Commit A pins today's behaviour — any staff user can use any cashier's till, and no cash row says who did.
 */
@DisplayName("T.2 — a till session belongs to its cashier")
class TillOwnershipIT extends AbstractIntegrationTest {

    static final UUID SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");
    static final UUID USD_FD_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000003");
    static final UUID USD_LOAN_PRODUCT = UUID.fromString("20000000-0000-0000-0000-000000000001");

    @Autowired TellerService tellerService;
    @Autowired LoanService loanService;
    @Autowired AccountService accountService;
    @Autowired TermDepositService termDepositService;
    @Autowired JdbcTemplate jdbc;

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("today: another staff user puts cash through a cashier's till on all three paths, unrecorded")
    void anyUserUsesAnyTill() {
        UUID customer = activeCustomer();
        UUID session = openTill("it-cashier");
        UUID savings = account(customer, "TO-CNT", "100.00");
        UUID loanAccount = account(customer, "TO-LN", "100.00");
        UUID loan = disbursedLoan(customer, loanAccount);
        UUID fd = approvedTermDeposit(customer);

        actAs("teller-b-sub", "teller-b", "ROLE_TELLER");
        tellerService.recordCashTransaction(session,
                new CashTransactionRequest(CashTransactionType.CASH_IN, new BigDecimal("50.00"), null, savings, "it"));
        loanService.makeRepayment(loan, new LoanRepaymentRequest(new BigDecimal("40.00"), null, "CASH",
                null, null, null, session));
        termDepositService.activate(fd, new TermDepositService.ActivateRequest(null, session), "teller-b");

        assertThat(jdbc.queryForObject("SELECT count(*) FROM cash_transactions WHERE session_id = ?",
                Integer.class, session)).isEqualTo(3);
        assertThat(jdbc.queryForList("SELECT created_by FROM cash_transactions WHERE session_id = ?",
                String.class, session)).as("no cash row says who posted it").containsOnlyNulls();
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** An open USD till whose cashier is {@code staffId}. */
    UUID openTill(String staffId) {
        UUID teller = UUID.randomUUID(), cashier = UUID.randomUUID(), session = UUID.randomUUID();
        jdbc.update("INSERT INTO tellers (id, name, branch_code, status) VALUES (?, ?, '001', 'ACTIVE')",
                teller, "T2 till " + teller.toString().substring(0, 6));
        jdbc.update("INSERT INTO cashiers (id, teller_id, staff_id) VALUES (?, ?, ?)", cashier, teller, staffId);
        jdbc.update("""
                INSERT INTO teller_sessions (id, teller_id, cashier_id, opening_balance, currency_code, status)
                VALUES (?, ?, ?, 1000.00, 'USD', 'OPEN')""", session, teller, cashier);
        return session;
    }

    UUID activeCustomer() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted,
                                       email_encrypted, phone_encrypted, date_of_birth, kyc_status, created_by)
                VALUES (?, ?, 'DEMO_ENC:Till', 'DEMO_ENC:Owner', 'DEMO_ENC:till@example.com',
                        'DEMO_ENC:+234 000 000 0004', DATE '1990-01-01', 'ACTIVE', 't2-it')""",
                id, "T2-" + id.toString().substring(0, 8));
        return id;
    }

    UUID account(UUID customer, String number, String balance) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', ?, 'USD', DATE '2025-01-01', 't2-it')""",
                id, number + "-" + id.toString().substring(0, 6), customer, SAVINGS_PRODUCT, new BigDecimal(balance));
        return id;
    }

    UUID disbursedLoan(UUID customer, UUID account) {
        LoanResponse applied = loanService.applyForLoan(new LoanApplicationRequest(
                customer, USD_LOAN_PRODUCT, account, new BigDecimal("600.00"), 12, "it"));
        loanService.approveLoan(applied.id(), "it");
        loanService.disburseLoan(applied.id());
        return applied.id();
    }

    UUID approvedTermDeposit(UUID customer) {
        UUID fd = accountService.openAccount(new OpenAccountRequest(customer, USD_FD_PRODUCT, AccountType.FIXED_DEPOSIT,
                null, new BigDecimal("5000.00"), 12, LockInFrequencyType.MONTHS,
                DepositAccountTerm.MaturityInstruction.HOLD, null)).id();
        accountService.approveAccount(fd);
        return fd;
    }

    static void actAs(String subject, String username, String... roles) {
        Jwt jwt = Jwt.withTokenValue("token").header("alg", "none").subject(subject)
                .claim("preferred_username", username).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt,
                List.of(roles).stream().map(SimpleGrantedAuthority::new).toList()));
    }
}
