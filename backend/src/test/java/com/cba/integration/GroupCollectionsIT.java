package com.cba.integration;

import com.cba.common.exception.CbaException;
import com.cba.common.time.BankTime;
import com.cba.group.GroupService;
import com.cba.group.dto.CollectionSheetResponse;
import com.cba.group.dto.CollectionSheetSaveRequest;
import com.cba.loan.LoanService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * G.1 G1b: a collection sheet is saved — each line a repayment of its loan on the meeting date, CASH into the saver's
 * own till or ACCOUNT from the borrower's own account, all lines or none. Before G1b nothing could record what a
 * meeting collected ({@code POST /collectionsheets/{id}/save} was a 404). Cash lines need a signed-in cashier (T.2), so
 * those saves call the service as that cashier; the rest go over HTTP.
 */
class GroupCollectionsIT extends AbstractIntegrationTest {

    static final ZoneId LAGOS = ZoneId.of("Africa/Lagos");
    static final UUID MAIN_BRANCH = UUID.fromString("10000000-0000-0000-0000-000000000002");
    static final UUID SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");
    static final UUID USD_LOAN_PRODUCT = UUID.fromString("20000000-0000-0000-0000-000000000001");

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired LoanService loanService;
    @Autowired GroupService groupService;

    @AfterEach
    void reset() {
        BankTime.useSystemClock(LAGOS);
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("save: a cash line into the cashier's till and an account line each repay their loan on the meeting date; balanced journals; saved once")
    void saveCashAndAccount() throws Exception {
        Meeting m = meeting("Cash", "Account");
        TillFixture.Cashier cashier = TillFixture.cashier(jdbc, "g1b");
        UUID till = TillFixture.openTill(jdbc, cashier.staffId().toString(), "USD");
        UUID ada = m.loans.get(0), bola = m.loans.get(1);
        BigDecimal adaDue = due(m.sheet, ada);
        BigDecimal bolaPart = new BigDecimal("40.00");
        BigDecimal bolaBalance = balance(m.accounts.get(1));

        cashier.signIn();
        CollectionSheetResponse saved = groupService.saveCollectionSheet(m.sheet, new CollectionSheetSaveRequest(till, List.of(
                new CollectionSheetSaveRequest.Line(ada, adaDue, "CASH", null),
                new CollectionSheetSaveRequest.Line(bola, bolaPart, "ACCOUNT", null))));

        assertThat(saved.status()).isEqualTo("PROCESSED");
        assertThat(saved.processedBy()).isEqualTo(cashier.username());
        assertThat(saved.processedAt()).isNotNull();
        assertThat(saved.tellerSessionId()).isEqualTo(till);
        CollectionSheetResponse.Item adaLine = item(saved, ada), bolaLine = item(saved, bola);
        assertThat(adaLine.collected()).isTrue();
        assertThat(adaLine.collectedAmount()).isEqualByComparingTo(adaDue);
        assertThat(adaLine.paymentMethod()).isEqualTo("CASH");
        assertThat(bolaLine.paymentMethod()).isEqualTo("ACCOUNT");
        assertThat(bolaLine.collectedAmount()).isEqualByComparingTo(bolaPart);
        assertThat(saved.totals()).singleElement().satisfies(t ->
                assertThat(t.collected()).isEqualByComparingTo(adaDue.add(bolaPart)));

        // Ada's first instalment is paid in full; Bola's account paid 40 and the instalment is partly paid.
        assertThat(jdbc.queryForObject("SELECT status FROM loan_repayment_schedule WHERE loan_id = ? AND installment_no = 1",
                String.class, ada)).isEqualTo("PAID");
        assertThat(paid(bola)).isEqualByComparingTo(bolaPart);
        assertThat(balance(m.accounts.get(1))).isEqualByComparingTo(bolaBalance.subtract(bolaPart));
        // The till counts the cash line, tagged with the loan.
        assertThat(jdbc.queryForObject("SELECT SUM(amount) FROM cash_transactions WHERE session_id = ? AND loan_id = ?",
                BigDecimal.class, till, ada)).isEqualByComparingTo(adaDue);
        // Each line posted one balanced journal, dated the meeting.
        for (CollectionSheetResponse.Item line : List.of(adaLine, bolaLine)) {
            assertThat(line.journalTransactionId()).isNotBlank();
            assertThat(jdbc.queryForObject("""
                    SELECT SUM(CASE WHEN entry_type = 'DEBIT' THEN amount ELSE -amount END) FROM journal_entries
                    WHERE transaction_id = ?""", BigDecimal.class, line.journalTransactionId())).isEqualByComparingTo("0");
            assertThat(jdbc.queryForObject("SELECT DISTINCT transaction_date FROM journal_entries WHERE transaction_id = ?",
                    LocalDate.class, line.journalTransactionId())).isEqualTo(m.date);
        }
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM audit_log WHERE entity_type = 'COLLECTION_SHEET' AND entity_id = ? AND action = 'PROCESSED'""",
                Integer.class, m.sheet.toString())).isEqualTo(1);

        // Saved once: a second save and a delete are refused, nothing more is posted.
        CbaException again = catchThrowableOfType(CbaException.class, () -> groupService.saveCollectionSheet(m.sheet,
                new CollectionSheetSaveRequest(till, List.of(
                        new CollectionSheetSaveRequest.Line(ada, BigDecimal.ONE, "CASH", null),
                        new CollectionSheetSaveRequest.Line(bola, BigDecimal.ONE, "ACCOUNT", null)))));
        assertThat(again.getErrorCode()).isEqualTo("SHEET_ALREADY_PROCESSED");
        SecurityContextHolder.clearContext();
        assertThat(error(HttpMethod.DELETE, "/api/v1/collectionsheets/" + m.sheet, null, 409)).isEqualTo("SHEET_ALREADY_PROCESSED");
        assertThat(paid(bola)).isEqualByComparingTo(bolaPart);

        JsonNode listed = ok(HttpMethod.GET, "/api/v1/groups/" + m.group + "/collectionsheets", null).get(0);
        assertThat(listed.get("status").asText()).isEqualTo("PROCESSED");
        assertThat(listed.get("processedBy").asText()).isEqualTo(cashier.username());
    }

    @Test
    @DisplayName("save: two saves of one sheet at once — one posts, the other is refused; the money moves once")
    void concurrentSavesPostOnce() throws Exception {
        Meeting m = meeting("Race");
        UUID ada = m.loans.get(0);
        BigDecimal before = balance(m.accounts.get(0));
        Map<String, Object> save = body("lines", List.of(line(ada, "30.00", "ACCOUNT")));
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            List<java.util.concurrent.Future<ResponseEntity<String>>> runs = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                runs.add(pool.submit(() -> {
                    start.await();
                    return send(HttpMethod.POST, "/api/v1/collectionsheets/" + m.sheet + "/save", save);
                }));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (var run : runs) statuses.add(run.get(60, java.util.concurrent.TimeUnit.SECONDS).getStatusCode().value());
            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdownNow();
        }
        assertThat(balance(m.accounts.get(0))).isEqualByComparingTo(before.subtract(new BigDecimal("30.00")));
        assertThat(paid(ada)).isEqualByComparingTo("30.00");
    }

    @Test
    @DisplayName("save: every structural problem is listed at once and nothing is saved")
    void structuralProblemsListedTogether() throws Exception {
        Meeting m = meeting("Shape", "Lines");
        UUID ada = m.loans.get(0);
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/collectionsheets/" + m.sheet + "/save", body(
                "lines", List.of(
                        line(ada, "10.00", "ACCOUNT"),
                        line(ada, "10.00", "ACCOUNT"),             // twice
                        line(UUID.randomUUID(), "10.00", "CASH"),  // not on the sheet
                        line(null, "1.00", "CASH"))));             // no loan
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(400);
        JsonNode errors = json.readTree(r.getBody()).get("errors");
        assertThat(codes(errors)).containsExactly("SHEET_LINES_INVALID",
                "DUPLICATE_LINE", "LOAN_NOT_ON_SHEET", "LOAN_REQUIRED", "MISSING_LINE");
        assertThat(errors.get(1).get("field").asText()).isEqualTo("lines[1]");

        r = send(HttpMethod.POST, "/api/v1/collectionsheets/" + m.sheet + "/save", body("lines", List.of(
                line(ada, "-1", "ACCOUNT"),
                line(m.loans.get(1), "10.005", "ACCOUNT"))));
        assertThat(codes(json.readTree(r.getBody()).get("errors")))
                .containsExactly("SHEET_LINES_INVALID", "INVALID_AMOUNT", "INVALID_AMOUNT");
        r = send(HttpMethod.POST, "/api/v1/collectionsheets/" + m.sheet + "/save", body("lines", List.of(
                line(ada, "10.00", "CHEQUE"),
                line(m.loans.get(1), "10.00", "CASH"))));       // cash, but no till named
        assertThat(codes(json.readTree(r.getBody()).get("errors")))
                .containsExactly("SHEET_LINES_INVALID", "INVALID_PAYMENT_METHOD", "TELLER_SESSION_REQUIRED");

        assertThat(sheetStatus(m.sheet)).isEqualTo("PENDING");
        assertThat(paid(ada)).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("save: a line refused while posting (more than owed, short of funds) undoes the lines already posted; every refusal listed")
    void refusalWhilePostingSavesNothing() throws Exception {
        Meeting m = meeting("Posted", "Undone", "Short");
        UUID ada = m.loans.get(0), bola = m.loans.get(1), chidi = m.loans.get(2);
        BigDecimal adaBalance = balance(m.accounts.get(0));
        jdbc.update("UPDATE accounts SET balance = 0 WHERE id = ?", m.accounts.get(2));
        int journals = journalCount(m.loans);

        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/collectionsheets/" + m.sheet + "/save", body("lines", List.of(
                line(ada, due(m.sheet, ada).toPlainString(), "ACCOUNT"),   // fine on its own
                line(bola, "999999.00", "ACCOUNT"),                       // more than the loan owes
                line(chidi, "20.00", "ACCOUNT"))));                       // the account is empty
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(400);
        JsonNode errors = json.readTree(r.getBody()).get("errors");
        assertThat(codes(errors)).hasSize(3).startsWith("SHEET_LINES_INVALID", "REPAYMENT_EXCEEDS_OUTSTANDING");
        assertThat(errors.get(1).get("field").asText()).isEqualTo("lines[1]");
        assertThat(errors.get(2).get("field").asText()).isEqualTo("lines[2]");

        // Ada's line had posted before the others were refused: it is gone too.
        assertThat(sheetStatus(m.sheet)).isEqualTo("PENDING");
        assertThat(paid(ada)).isEqualByComparingTo("0");
        assertThat(balance(m.accounts.get(0))).isEqualByComparingTo(adaBalance);
        assertThat(journalCount(m.loans)).isEqualTo(journals);
    }

    @Test
    @DisplayName("save: only on the meeting day; an unsaved sheet can be deleted and generated again")
    void meetingDayOnly() throws Exception {
        Meeting m = meeting("Date");
        List<Map<String, Object>> lines = List.of(line(m.loans.get(0), "0", null));

        at(m.date.plusDays(1));
        assertThat(error(HttpMethod.POST, "/api/v1/collectionsheets/" + m.sheet + "/save", body("lines", lines), 409))
                .isEqualTo("SHEET_DATE_PASSED");
        at(m.date.minusDays(1));
        assertThat(error(HttpMethod.POST, "/api/v1/collectionsheets/" + m.sheet + "/save", body("lines", lines), 409))
                .isEqualTo("SHEET_DATE_NOT_REACHED");

        at(m.date);
        ok(HttpMethod.DELETE, "/api/v1/collectionsheets/" + m.sheet, null);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM collection_sheets WHERE id = ?", Integer.class, m.sheet)).isZero();
        assertThat(error(HttpMethod.DELETE, "/api/v1/collectionsheets/" + m.sheet, null, 404)).isEqualTo("COLLECTIONSHEET_NOT_FOUND");
        ok(HttpMethod.POST, "/api/v1/collectionsheets", body("groupId", m.group, "meetingDate", m.date.toString()));
    }

    @Test
    @DisplayName("save: a member who paid nothing is recorded with 0; the instalment stays unpaid")
    void zeroIsRecorded() throws Exception {
        Meeting m = meeting("Nothing");
        UUID ada = m.loans.get(0);
        JsonNode saved = ok(HttpMethod.POST, "/api/v1/collectionsheets/" + m.sheet + "/save",
                body("lines", List.of(line(ada, "0", null))));
        assertThat(saved.get("status").asText()).isEqualTo("PROCESSED");
        JsonNode item = saved.get("items").get(0);
        assertThat(item.get("collected").asBoolean()).isFalse();
        assertThat(item.get("collectedAmount").decimalValue()).isEqualByComparingTo("0");
        assertThat(item.path("paymentMethod").isMissingNode() || item.get("paymentMethod").isNull()).isTrue();
        assertThat(item.path("journalTransactionId").isMissingNode() || item.get("journalTransactionId").isNull()).isTrue();
        assertThat(paid(ada)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT status FROM loan_repayment_schedule WHERE loan_id = ? AND installment_no = 1",
                String.class, ada)).isNotEqualTo("PAID");
    }

    @Test
    @DisplayName("save: cash only through the saver's own till, in the loan's currency")
    void tillChecks() throws Exception {
        Meeting m = meeting("Till");
        UUID ada = m.loans.get(0);
        BigDecimal due = due(m.sheet, ada);
        TillFixture.Cashier owner = TillFixture.cashier(jdbc, "own"), other = TillFixture.cashier(jdbc, "other");
        UUID till = TillFixture.openTill(jdbc, owner.staffId().toString(), "USD");
        UUID nairaTill = TillFixture.openTill(jdbc, other.staffId().toString(), "NGN");

        other.signIn();
        CbaException notOwned = catchThrowableOfType(CbaException.class, () -> groupService.saveCollectionSheet(m.sheet,
                new CollectionSheetSaveRequest(till, List.of(new CollectionSheetSaveRequest.Line(ada, due, "CASH", null)))));
        assertThat(notOwned.getErrorCode()).isEqualTo("SESSION_NOT_OWNED");

        CbaException currency = catchThrowableOfType(CbaException.class, () -> groupService.saveCollectionSheet(m.sheet,
                new CollectionSheetSaveRequest(nairaTill, List.of(new CollectionSheetSaveRequest.Line(ada, due, "CASH", null)))));
        assertThat(currency.getErrorCode()).isEqualTo("SHEET_LINES_INVALID");
        assertThat(currency.getDetails()).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo("CURRENCY_MISMATCH");
            assertThat(d.field()).isEqualTo("lines[0]");
        });

        assertThat(sheetStatus(m.sheet)).isEqualTo("PENDING");
        assertThat(paid(ada)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cash_transactions WHERE loan_id = ?", Integer.class, ada)).isZero();
    }

    // ── a meeting: an active group, members with loans through it, the clock on the first due date, a sheet ──

    record Meeting(UUID group, UUID sheet, LocalDate date, List<UUID> loans, List<UUID> accounts) {}

    Meeting meeting(String... lastNames) throws Exception {
        UUID group = UUID.fromString(ok(HttpMethod.POST, "/api/v1/groups", body("name",
                "G1b " + UUID.randomUUID().toString().substring(0, 6), "officeId", MAIN_BRANCH)).get("id").asText());
        ok(HttpMethod.POST, "/api/v1/groups/" + group + "/activate", null);
        List<UUID> loans = new ArrayList<>(), accounts = new ArrayList<>();
        for (String last : lastNames) {
            UUID customer = customer(last);
            ok(HttpMethod.POST, "/api/v1/groups/" + group + "/members/" + customer, null);
            UUID account = savings(customer);
            UUID loan = UUID.fromString(ok(HttpMethod.POST, "/api/v1/loans", body("customerId", customer,
                    "productId", USD_LOAN_PRODUCT, "linkedAccountId", account, "principalAmount", new BigDecimal("1200.00"),
                    "termMonths", 12, "groupId", group)).get("id").asText());
            loanService.approveLoan(loan, "it");
            loanService.disburseLoan(loan);
            loans.add(loan);
            accounts.add(account);
        }
        LocalDate date = jdbc.queryForObject(
                "SELECT due_date FROM loan_repayment_schedule WHERE loan_id = ? AND installment_no = 1", LocalDate.class, loans.get(0));
        at(date);
        UUID sheet = UUID.fromString(ok(HttpMethod.POST, "/api/v1/collectionsheets",
                body("groupId", group, "meetingDate", date.toString())).get("id").asText());
        return new Meeting(group, sheet, date, loans, accounts);
    }

    static void at(LocalDate date) {
        BankTime.useClock(Clock.fixed(date.atTime(LocalTime.NOON).atZone(LAGOS).toInstant(), LAGOS));
    }

    UUID customer(String last) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted,
                                       email_encrypted, phone_encrypted, date_of_birth, kyc_status, created_by)
                VALUES (?, ?, 'DEMO_ENC:Member', ?, 'DEMO_ENC:g1b@example.com', 'DEMO_ENC:+234 803 000 0010',
                        DATE '1990-01-01', 'ACTIVE', 'g1b-it')""",
                id, "G1B-" + id.toString().substring(0, 8), "DEMO_ENC:" + last);
        return id;
    }

    UUID savings(UUID customer) {
        UUID account = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', 100.00, 'USD', DATE '2025-01-01', 'g1b-it')""",
                account, "G1B-SAV-" + account.toString().substring(0, 6), customer, SAVINGS_PRODUCT);
        return account;
    }

    /**
     * What is due on the sheet, in whole cents: the schedule holds instalments to 4 decimal places, cash and account
     * debits move whole cents, so paying an instalment in full means paying it rounded up (the fraction prepays the
     * next one).
     */
    BigDecimal due(UUID sheet, UUID loan) {
        return jdbc.queryForObject("SELECT due_amount FROM collection_sheet_items WHERE collection_sheet_id = ? AND loan_id = ?",
                BigDecimal.class, sheet, loan).setScale(2, RoundingMode.CEILING);
    }

    BigDecimal paid(UUID loan) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(total_paid), 0) FROM loan_repayment_schedule WHERE loan_id = ?",
                BigDecimal.class, loan);
    }

    BigDecimal balance(UUID account) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class, account);
    }

    String sheetStatus(UUID sheet) {
        return jdbc.queryForObject("SELECT status FROM collection_sheets WHERE id = ?", String.class, sheet);
    }

    int journalCount(List<UUID> loans) {
        return loans.stream().mapToInt(l -> jdbc.queryForObject(
                "SELECT COUNT(*) FROM journal_entries WHERE entity_id = ?", Integer.class, l)).sum();
    }

    static CollectionSheetResponse.Item item(CollectionSheetResponse sheet, UUID loan) {
        return sheet.items().stream().filter(i -> loan.equals(i.loanId())).findFirst().orElseThrow();
    }

    static Map<String, Object> line(UUID loan, String amount, String method) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("loanId", loan);
        m.put("amount", new BigDecimal(amount));
        if (method != null) m.put("paymentMethod", method);
        return m;
    }

    static List<String> codes(JsonNode errors) {
        List<String> out = new ArrayList<>();
        errors.forEach(e -> out.add(e.get("code").asText()));
        return out;
    }

    JsonNode ok(HttpMethod method, String path, Object body) throws Exception {
        ResponseEntity<String> r = send(method, path, body);
        assertThat(r.getStatusCode().is2xxSuccessful()).as(method + " " + path + " " + r.getBody()).isTrue();
        return r.getBody() == null ? null : json.readTree(r.getBody()).get("data");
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
