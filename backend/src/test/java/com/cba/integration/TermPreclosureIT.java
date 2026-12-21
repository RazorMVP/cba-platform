package com.cba.integration;

import com.cba.account.AccountService;
import com.cba.account.AccountType;
import com.cba.account.dto.OpenAccountRequest;
import com.cba.account.term.DepositAccountTerm;
import com.cba.account.term.TermDepositService;
import com.cba.common.exception.CbaException;
import com.cba.product.LockInFrequencyType;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * GL posting PR 3c (plan {@code docs/plans/2026-12-21-gl-pr3-term-deposits.md}, D3a): closing a term deposit before
 * maturity. Commit A pins today's behaviour — there is no way to close one early: the command is unknown and the
 * money is locked until maturity.
 */
@DisplayName("PR 3c — term deposit pre-closure")
class TermPreclosureIT extends AbstractIntegrationTest {

    static final UUID USD_FD_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000003");
    static final UUID USD_SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");

    @Autowired AccountService accountService;
    @Autowired TermDepositService termDepositService;
    @Autowired JdbcTemplate jdbc;
    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;

    @Test
    @DisplayName("today: prematureClose is an unknown command and the money stays locked until maturity")
    void noWayToCloseEarly() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID fd = runningDeposit(customer, savings, LocalDate.of(2026, 6, 21));

        ResponseEntity<String> close = send(HttpMethod.POST, "/api/v1/accounts/" + fd + "?command=prematureClose",
                body("reason", "customer needs the money"));
        assertThat(close.getStatusCode().value()).isEqualTo(400);
        assertThat(errorCode(close)).isEqualTo("UNKNOWN_COMMAND");
        assertThat(error(() -> accountService.withdraw(fd, new BigDecimal("1.00"), "early", "it")))
                .isEqualTo("TERM_DEPOSIT_LOCKED");
        assertThat(balance(fd)).isEqualByComparingTo("5000.00");
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** A funded 12-month USD deposit of 5,000 at 5 %, moved back so it started on {@code start}. */
    UUID runningDeposit(UUID customer, UUID funding, LocalDate start) {
        UUID fd = accountService.openAccount(new OpenAccountRequest(customer, USD_FD_PRODUCT, AccountType.FIXED_DEPOSIT,
                null, new BigDecimal("5000.00"), 12, LockInFrequencyType.MONTHS,
                DepositAccountTerm.MaturityInstruction.HOLD, null)).id();
        accountService.approveAccount(fd);
        termDepositService.activate(fd, new TermDepositService.ActivateRequest(funding, null), "it");
        jdbc.update("""
                UPDATE deposit_account_terms SET start_date = ?, maturity_date = ?, interest_accrued_through = ?,
                       interest_accrued = 0 WHERE account_id = ?""", start, start.plusMonths(12), start, fd);
        return fd;
    }

    UUID activeCustomer() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted,
                                       email_encrypted, phone_encrypted, date_of_birth, kyc_status, created_by)
                VALUES (?, ?, 'DEMO_ENC:Term', 'DEMO_ENC:Preclosure', 'DEMO_ENC:tp@example.com',
                        'DEMO_ENC:+234 000 000 0006', DATE '1990-01-01', 'ACTIVE', 'pr3c-it')""",
                id, "TP-" + id.toString().substring(0, 8));
        return id;
    }

    UUID savings(UUID customer, String balance) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', ?, 'USD', DATE '2025-01-01', 'pr3c-it')""",
                id, "TP-SAV-" + id.toString().substring(0, 6), customer, USD_SAVINGS_PRODUCT, new BigDecimal(balance));
        return id;
    }

    BigDecimal balance(UUID account) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class, account);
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
