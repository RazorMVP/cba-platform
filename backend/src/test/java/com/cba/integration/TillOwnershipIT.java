package com.cba.integration;

import com.cba.account.AccountService;
import com.cba.account.AccountType;
import com.cba.account.dto.OpenAccountRequest;
import com.cba.account.term.DepositAccountTerm;
import com.cba.account.term.TermDepositService;
import com.cba.common.exception.CbaException;
import com.cba.loan.LoanService;
import com.cba.loan.dto.LoanApplicationRequest;
import com.cba.loan.dto.LoanRepaymentRequest;
import com.cba.loan.dto.LoanResponse;
import com.cba.product.LockInFrequencyType;
import com.cba.teller.CashTransactionType;
import com.cba.teller.TellerService;
import com.cba.teller.dto.CashTransactionRequest;
import com.cba.teller.dto.CloseSessionRequest;
import com.cba.teller.dto.OpenSessionRequest;
import com.cba.teller.dto.SessionResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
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
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * T.2 (plan {@code docs/plans/2026-12-21-t2-till-ownership.md}, D1a–D4a): a till session belongs to its cashier.
 * Only the cashier's own user puts cash through it — counter, loan and term-deposit funding alike; the cashier or an
 * ADMIN opens and closes it; every cash row and session records who acted. Identities are real JWTs (Keycloak
 * {@code sub} + {@code preferred_username}), as {@code CustomerOwnershipIT} does.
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
    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("only the cashier puts cash through their till — counter, loan and term deposit — and is recorded")
    void onlyTheCashier() {
        UUID customer = activeCustomer();
        TillFixture.Cashier ada = TillFixture.cashier(jdbc, "ada");
        TillFixture.Cashier ben = TillFixture.cashier(jdbc, "ben");
        UUID session = TillFixture.openTill(jdbc, ada.staffId().toString(), "USD");
        UUID savings = account(customer, "TO-CNT", "100.00");
        UUID loan = disbursedLoan(customer, account(customer, "TO-LN", "100.00"));
        UUID fd = approvedTermDeposit(customer);

        ben.signIn();
        assertCode(() -> counterCash(session, savings), "SESSION_NOT_OWNED");
        assertCode(() -> loanCash(loan, session), "SESSION_NOT_OWNED");
        assertCode(() -> fundTermDeposit(fd, session, ben.username()), "SESSION_NOT_OWNED");
        assertThat(cashRows(session)).as("nothing reaches the till").isZero();
        assertThat(balance(savings)).isEqualByComparingTo("100.00");
        assertThat(status(fd)).as("the deposit stays unfunded").isEqualTo("APPROVED");

        ada.signIn();
        counterCash(session, savings);
        loanCash(loan, session);
        fundTermDeposit(fd, session, ada.username());
        assertThat(cashRows(session)).isEqualTo(3);
        assertThat(jdbc.queryForList("SELECT created_by FROM cash_transactions WHERE session_id = ?",
                String.class, session)).as("each cash row names who posted it").containsOnly(ada.username());
        assertThat(status(fd)).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("an ADMIN can't post cash through a cashier's till, but can open and close it; both are recorded")
    void adminOpensAndClosesButNeverPosts() {
        UUID customer = activeCustomer();
        TillFixture.Cashier ada = TillFixture.cashier(jdbc, "ada");
        TillFixture.Cashier head = TillFixture.cashier(jdbc, "head");
        TillFixture.Cashier ben = TillFixture.cashier(jdbc, "ben");
        UUID[] tellerAndCashier = cashierWithoutSession(ada.staffId().toString());

        ben.signIn();
        assertCode(() -> tellerService.openSession(tellerAndCashier[0], tellerAndCashier[1],
                new OpenSessionRequest(new BigDecimal("500.00"), "USD")), "SESSION_NOT_OWNED");

        head.signIn("ROLE_ADMIN");
        SessionResponse opened = tellerService.openSession(tellerAndCashier[0], tellerAndCashier[1],
                new OpenSessionRequest(new BigDecimal("500.00"), "USD"));
        assertThat(opened.openedBy()).isEqualTo(head.username());
        UUID savings = account(customer, "TO-ADM", "100.00");
        assertCode(() -> counterCash(opened.id(), savings), "SESSION_NOT_OWNED");

        ben.signIn();
        assertCode(() -> tellerService.closeSession(opened.id(), new CloseSessionRequest(new BigDecimal("500.00"), "x")),
                "SESSION_NOT_OWNED");

        head.signIn("ROLE_ADMIN");
        SessionResponse closed = tellerService.closeSession(opened.id(),
                new CloseSessionRequest(new BigDecimal("500.00"), "abandoned till closed by head teller"));
        assertThat(closed.closedBy()).isEqualTo(head.username());
        assertThat(jdbc.queryForObject("""
                SELECT new_values::jsonb ->> 'byCashier' FROM audit_log
                WHERE entity_type = 'TellerSession' AND entity_id = ? AND action = 'CLOSE'""",
                String.class, opened.id().toString())).as("a close by someone else is audited as such").isEqualTo("false");
    }

    @Test
    @DisplayName("a free-text cashier can't be used by anyone; a user with no staff record can't use any till")
    void unlinkedCashiersAndUsers() {
        UUID customer = activeCustomer();
        UUID savings = account(customer, "TO-UNL", "100.00");
        TillFixture.Cashier ada = TillFixture.cashier(jdbc, "ada");

        UUID legacy = TillFixture.openTill(jdbc, "STF-0042", "USD");
        ada.signIn();
        assertCode(() -> counterCash(legacy, savings), "CASHIER_NOT_LINKED");

        UUID adasTill = TillFixture.openTill(jdbc, ada.staffId().toString(), "USD");
        TillFixture.signIn("kc-nobody-" + UUID.randomUUID(), "nobody-" + UUID.randomUUID(), "ROLE_TELLER");
        assertCode(() -> counterCash(adasTill, savings), "USER_NOT_LINKED");
        assertThat(cashRows(legacy) + cashRows(adasTill)).isZero();
    }

    @Test
    @DisplayName("a cashier must be a staff record; a staff record has one user, linked and unlinked over HTTP")
    void staffLinks() throws Exception {
        UUID teller = UUID.randomUUID();
        jdbc.update("INSERT INTO tellers (id, name, branch_code, status) VALUES (?, ?, '001', 'ACTIVE')",
                teller, "T2 assign " + teller.toString().substring(0, 6));
        assertThat(error(send(HttpMethod.POST, "/api/v1/tellers/" + teller + "/cashiers",
                Map.of("staffId", "STF-0042", "fullDay", true)))).isEqualTo("STAFF_NOT_FOUND");

        TillFixture.Cashier ada = TillFixture.cashier(jdbc, "ada");
        ResponseEntity<String> assigned = send(HttpMethod.POST, "/api/v1/tellers/" + teller + "/cashiers",
                Map.of("staffId", ada.staffId().toString(), "fullDay", true));
        assertThat(assigned.getStatusCode().is2xxSuccessful()).as(assigned.getBody()).isTrue();
        assertThat(data(assigned).get("staffName").asText()).isEqualTo("Till " + jdbc.queryForObject(
                "SELECT last_name FROM staff WHERE id = ?", String.class, ada.staffId()));

        TillFixture.Cashier ben = TillFixture.cashier(jdbc, "ben");
        assertThat(error(send(HttpMethod.PUT, "/api/v1/users/" + ben.userId() + "/staff",
                Map.of("staffId", ada.staffId().toString())))).isEqualTo("STAFF_ALREADY_LINKED");

        Map<String, Object> unlink = new HashMap<>();
        unlink.put("staffId", null);
        assertThat(data(send(HttpMethod.PUT, "/api/v1/users/" + ada.userId() + "/staff", unlink))
                .get("staffId").isNull()).isTrue();
        JsonNode linked = data(send(HttpMethod.PUT, "/api/v1/users/" + ben.userId() + "/staff",
                Map.of("staffId", ada.staffId().toString())));
        assertThat(linked.get("staffId").asText()).isEqualTo(ada.staffId().toString());

        // Ben is now Ada's staff record, so Ada's till is his and no longer hers.
        UUID customer = activeCustomer();
        UUID savings = account(customer, "TO-LNK", "100.00");
        UUID till = TillFixture.openTill(jdbc, ada.staffId().toString(), "USD");
        ada.signIn();
        assertCode(() -> counterCash(till, savings), "USER_NOT_LINKED");
        ben.signIn();
        counterCash(till, savings);
        assertThat(cashRows(till)).isEqualTo(1);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    void counterCash(UUID session, UUID account) {
        tellerService.recordCashTransaction(session,
                new CashTransactionRequest(CashTransactionType.CASH_IN, new BigDecimal("50.00"), null, account, "it"));
    }

    void loanCash(UUID loan, UUID session) {
        loanService.makeRepayment(loan, new LoanRepaymentRequest(new BigDecimal("40.00"), null, "CASH",
                null, null, null, session));
    }

    void fundTermDeposit(UUID fd, UUID session, String actor) {
        termDepositService.activate(fd, new TermDepositService.ActivateRequest(null, session), actor);
    }

    static void assertCode(ThrowingCallable call, String code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(CbaException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(code));
    }

    /** A teller and a cashier for {@code staffId}, with no session yet today. */
    UUID[] cashierWithoutSession(String staffId) {
        UUID teller = UUID.randomUUID(), cashier = UUID.randomUUID();
        jdbc.update("INSERT INTO tellers (id, name, branch_code, status) VALUES (?, ?, '001', 'ACTIVE')",
                teller, "T2 open " + teller.toString().substring(0, 6));
        jdbc.update("INSERT INTO cashiers (id, teller_id, staff_id) VALUES (?, ?, ?)", cashier, teller, staffId);
        return new UUID[] {teller, cashier};
    }

    int cashRows(UUID session) {
        return jdbc.queryForObject("SELECT count(*) FROM cash_transactions WHERE session_id = ?", Integer.class, session);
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

    ResponseEntity<String> send(HttpMethod method, String path, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(path, method, new HttpEntity<>(body, headers), String.class);
    }

    JsonNode data(ResponseEntity<String> response) throws Exception {
        assertThat(response.getStatusCode().is2xxSuccessful()).as(response.getBody()).isTrue();
        return json.readTree(response.getBody()).get("data");
    }

    String error(ResponseEntity<String> response) throws Exception {
        assertThat(response.getStatusCode().is4xxClientError()).as(response.getBody()).isTrue();
        return json.readTree(response.getBody()).get("errors").get(0).get("code").asText();
    }
}
