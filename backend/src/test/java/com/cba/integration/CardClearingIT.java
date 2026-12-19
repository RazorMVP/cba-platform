package com.cba.integration;


import com.cba.common.time.BankTime;
import com.cba.account.AccountController;
import com.cba.account.AccountService;
import com.cba.account.CardInterchangeDirection;
import com.cba.account.dto.CardCaptureRequest;
import com.cba.account.dto.CardDebitRequest;
import com.cba.account.dto.CardHoldRequest;
import com.cba.account.dto.CardHoldResult;
import com.cba.account.dto.CardReleaseRequest;
import com.cba.accounting.GlAccountingService;
import com.cba.cob.CobJobDefinition;
import com.cba.common.exception.CbaException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Card clearing over real PostgreSQL (backlog 15a): a hold becomes a debit at clearing with
 * DR customer deposit / CR 2300 Card Scheme Settlement Payable; a single-message 0200 debits at
 * once; a reversal of a completed debit refunds it; expired holds are swept by the CoB job.
 */
@DisplayName("Card clearing — holds become debits, journals post to 2300")
class CardClearingIT extends AbstractIntegrationTest {

    static final UUID DEMO_CUSTOMER = UUID.fromString("30000000-0000-0000-0000-000000000001");
    static final UUID SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");

    @Autowired AccountService accountService;
    @Autowired AccountController accountController;
    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired JobLauncher jobLauncher;
    @Autowired @Qualifier("holdExpiryBatchJob") Job holdExpiryJob;
    @Autowired GlAccountingService glAccountingService;

    @AfterEach
    void clearAuth() {
        SecurityContextHolder.clearContext();
    }

    /** A USD savings account whose spendable amount is exactly {@code spendable} (product minimum balance added). */
    private UUID account(String spendable) {
        return account(spendable, "USD");
    }

    private UUID account(String spendable, String currency) {
        BigDecimal minimum = jdbc.queryForObject(
                "SELECT COALESCE(minimum_balance, 0) FROM deposit_products WHERE id = ?", BigDecimal.class, SAVINGS_PRODUCT);
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', ?, ?, DATE '2025-01-01', 'card-clearing-it')""",
                id, "CC-" + id.toString().substring(0, 8), DEMO_CUSTOMER, SAVINGS_PRODUCT,
                new BigDecimal(spendable).add(minimum), currency);
        return id;
    }

    private BigDecimal balance(UUID account) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class, account);
    }

    private String holdStatus(String reference) {
        return jdbc.queryForObject("SELECT status FROM account_holds WHERE external_reference = ?", String.class, reference);
    }

    private void hold(UUID id, String ref, String amount) {
        assertThat(accountService.placeCardHold(id, new CardHoldRequest(ref, new BigDecimal(amount), "USD"), "it")
                .approved()).isTrue();
    }

    private CardHoldResult capture(UUID id, String ref, String amount) {
        return accountService.captureCardHold(id, ref, new CardCaptureRequest(new BigDecimal(amount), "USD"), "it");
    }

    /** "SIDE GLCODE AMOUNT CCY" for every card journal line of the account with this reference. */
    private List<String> lines(UUID account, String reference) {
        return jdbc.queryForList("""
                SELECT je.entry_type || ' ' || g.gl_code || ' ' || je.amount || ' ' || je.currency_code
                FROM journal_entries je JOIN gl_accounts g ON g.id = je.gl_account_id
                WHERE je.entity_type = 'CARD' AND je.entity_id = ? AND je.reference_number = ?
                ORDER BY je.entry_type, g.gl_code""", String.class, account, reference);
    }

    /** Net of the account's card journals per currency: zero when every journal balances. */
    private void assertCardJournalsBalanced(UUID account) {
        BigDecimal net = jdbc.queryForObject("""
                SELECT COALESCE(SUM(CASE WHEN entry_type = 'DEBIT' THEN amount ELSE -amount END), 0)
                FROM journal_entries WHERE entity_type = 'CARD' AND entity_id = ?""", BigDecimal.class, account);
        assertThat(net).isEqualByComparingTo("0");
    }

    private long cardJournalLines(UUID account) {
        return jdbc.queryForObject("SELECT count(*) FROM journal_entries WHERE entity_type = 'CARD' AND entity_id = ?",
                Long.class, account);
    }

    @Test
    @DisplayName("clearing: the hold becomes a debit; DR deposit / CR 2300 posts, balanced")
    void capture_debitsAndPosts() {
        UUID id = account("500.00");
        BigDecimal before = balance(id);
        hold(id, "CARD-C-1", "100.00");
        assertThat(accountService.cardFunds(id).availableBalance()).isEqualByComparingTo("400.00");

        CardHoldResult r = capture(id, "CARD-C-1", "100.00");

        assertThat(r.approved()).as(r.reason()).isTrue();
        assertThat(r.status()).isEqualTo("CAPTURED");
        assertThat(balance(id)).isEqualByComparingTo(before.subtract(new BigDecimal("100.00")));
        assertThat(accountService.cardFunds(id).availableBalance()).isEqualByComparingTo("400.00");
        List<String> journal = lines(id, "CARD-C-1");
        assertThat(journal).contains("CREDIT 2300 100.0000 USD");
        assertThat(journal).anyMatch(l -> l.startsWith("DEBIT ") && l.endsWith(" 100.0000 USD"));
        assertCardJournalsBalanced(id);
        assertThat(jdbc.queryForObject("SELECT transaction_type FROM transactions WHERE account_id = ? AND reference_number = ?",
                String.class, id, "CARD-C-1")).isEqualTo("CARD_PURCHASE");
    }

    @Test
    @DisplayName("partial clearing debits the presented amount and frees the rest of the hold")
    void partialCapture() {
        UUID id = account("500.00");
        hold(id, "CARD-P-1", "100.00");
        assertThat(capture(id, "CARD-P-1", "60.00").approved()).isTrue();
        assertThat(accountService.cardFunds(id).availableBalance()).isEqualByComparingTo("440.00");
        assertThat(lines(id, "CARD-P-1")).contains("CREDIT 2300 60.0000 USD");
    }

    @Test
    @DisplayName("idempotent: the same clearing again debits nothing more; another amount is REFERENCE_CONFLICT")
    void captureIdempotent() {
        UUID id = account("500.00");
        BigDecimal before = balance(id);
        hold(id, "CARD-I-1", "100.00");
        assertThat(capture(id, "CARD-I-1", "100.00").approved()).isTrue();
        assertThat(capture(id, "CARD-I-1", "100.0000").approved()).isTrue();
        CardHoldResult other = capture(id, "CARD-I-1", "90.00");
        assertThat(other.approved()).isFalse();
        assertThat(other.reason()).isEqualTo("REFERENCE_CONFLICT");
        assertThat(balance(id)).isEqualByComparingTo(before.subtract(new BigDecimal("100.00")));
        assertThat(cardJournalLines(id)).isEqualTo(2);
    }

    @Test
    @DisplayName("refused: released hold, more than authorized, unknown reference, other currency — nothing posts")
    void captureRefusals() {
        UUID id = account("500.00");
        hold(id, "CARD-X-1", "100.00");
        assertThat(capture(id, "CARD-X-1", "100.01").reason()).isEqualTo("AMOUNT_EXCEEDS_HOLD");
        assertThat(accountService.captureCardHold(id, "CARD-X-1", new CardCaptureRequest(new BigDecimal("10"), "EUR"), "it")
                .reason()).isEqualTo("CURRENCY_MISMATCH");
        assertThat(capture(id, "CARD-NOPE", "10.00").reason()).isEqualTo("HOLD_NOT_FOUND");
        accountService.releaseCardHold(id, "CARD-X-1", "it");
        assertThat(capture(id, "CARD-X-1", "100.00").reason()).isEqualTo("HOLD_RELEASED");
        assertThat(cardJournalLines(id)).isZero();
    }

    @Test
    @DisplayName("a live hold clears even if the account was frozen after the authorization (funds were reserved)")
    void liveHold_clearsOnFrozenAccount() {
        UUID id = account("500.00");
        hold(id, "CARD-F-1", "100.00");
        jdbc.update("UPDATE accounts SET status = 'FROZEN' WHERE id = ?", id);
        assertThat(capture(id, "CARD-F-1", "100.00").approved()).isTrue();
    }

    @Test
    @DisplayName("late presentment (hold expired): debits under the withdrawal rules, or is refused — never force-posted")
    void latePresentment() {
        UUID ok = account("500.00");
        hold(ok, "CARD-L-1", "100.00");
        jdbc.update("UPDATE account_holds SET expiry_date = CURRENT_DATE - 1 WHERE external_reference = 'CARD-L-1'");
        assertThat(capture(ok, "CARD-L-1", "100.00").approved()).isTrue();

        UUID frozen = account("500.00");
        hold(frozen, "CARD-L-2", "100.00");
        jdbc.update("UPDATE account_holds SET expiry_date = CURRENT_DATE - 1 WHERE external_reference = 'CARD-L-2'");
        jdbc.update("UPDATE accounts SET status = 'FROZEN' WHERE id = ?", frozen);
        CardHoldResult refused = capture(frozen, "CARD-L-2", "100.00");
        assertThat(refused.approved()).isFalse();
        assertThat(refused.reason()).isEqualTo("ACCOUNT_NOT_ACTIVE");

        UUID spent = account("500.00");
        hold(spent, "CARD-L-3", "400.00");
        jdbc.update("UPDATE account_holds SET expiry_date = CURRENT_DATE - 1 WHERE external_reference = 'CARD-L-3'");
        hold(spent, "CARD-L-4", "300.00");   // the expired hold no longer reserved those funds
        assertThat(capture(spent, "CARD-L-3", "400.00").reason()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(cardJournalLines(frozen) + cardJournalLines(spent)).isZero();
    }

    @Test
    @DisplayName("0200: card-debits debits at once (cash), idempotent; a reversal refunds DR 2300 / CR deposit")
    void singleMessageDebit_andRefund() {
        UUID id = account("500.00");
        BigDecimal before = balance(id);
        CardDebitRequest atm = new CardDebitRequest("CARD-ATM-1", new BigDecimal("200.00"), "USD", true);

        assertThat(accountService.cardDebit(id, atm, "it").approved()).isTrue();
        assertThat(accountService.cardDebit(id, atm, "it").approved()).isTrue();   // retry
        assertThat(balance(id)).isEqualByComparingTo(before.subtract(new BigDecimal("200.00")));
        assertThat(jdbc.queryForObject("SELECT transaction_type FROM transactions WHERE account_id = ? AND reference_number = ?",
                String.class, id, "CARD-ATM-1")).isEqualTo("CARD_CASH_WITHDRAWAL");
        assertThat(accountService.cardDebit(id,
                new CardDebitRequest("CARD-ATM-2", new BigDecimal("400.00"), "USD", true), "it").reason())
                .isEqualTo("INSUFFICIENT_FUNDS");

        CardHoldResult refund = accountService.releaseCardHold(id, "CARD-ATM-1", "it");
        assertThat(refund.approved()).isTrue();
        assertThat(refund.status()).isEqualTo("REFUNDED");
        assertThat(accountService.releaseCardHold(id, "CARD-ATM-1", "it").approved()).isTrue();   // retry
        assertThat(balance(id)).isEqualByComparingTo(before);
        assertThat(lines(id, "CARD-ATM-1")).contains("CREDIT 2300 200.0000 USD", "DEBIT 2300 200.0000 USD");
        assertCardJournalsBalanced(id);
        assertThat(accountService.cardDebit(id, atm, "it").reason()).isEqualTo("HOLD_RELEASED");
    }

    @Test
    @DisplayName("partial reversal refunds only its amount; without a reversal key once; more than captured or another currency is refused")
    void partialRefund() {
        UUID id = account("500.00");
        BigDecimal before = balance(id);
        accountService.cardDebit(id, new CardDebitRequest("CARD-PR-1", new BigDecimal("200.00"), "USD", true), "it");

        assertThat(accountService.releaseCardHold(id, "CARD-PR-1",
                new CardReleaseRequest(new BigDecimal("200.01"), "USD", null), "it").reason()).isEqualTo("AMOUNT_EXCEEDS_CAPTURED");
        assertThat(accountService.releaseCardHold(id, "CARD-PR-1",
                new CardReleaseRequest(new BigDecimal("50.00"), "EUR", null), "it").reason()).isEqualTo("CURRENCY_MISMATCH");

        CardHoldResult partial = accountService.releaseCardHold(id, "CARD-PR-1",
                new CardReleaseRequest(new BigDecimal("50.00"), "USD", null), "it");
        assertThat(partial.approved()).isTrue();
        assertThat(balance(id)).isEqualByComparingTo(before.subtract(new BigDecimal("150.00")));
        // the same keyless reversal again is done; a second, different keyless refund is refused
        assertThat(accountService.releaseCardHold(id, "CARD-PR-1",
                new CardReleaseRequest(new BigDecimal("50.00"), "USD", null), "it").approved()).isTrue();
        assertThat(accountService.releaseCardHold(id, "CARD-PR-1",
                new CardReleaseRequest(new BigDecimal("60.00"), "USD", null), "it").reason()).isEqualTo("ALREADY_REFUNDED");
        assertThat(balance(id)).isEqualByComparingTo(before.subtract(new BigDecimal("150.00")));
        assertThat(lines(id, "CARD-PR-1")).contains("DEBIT 2300 50.0000 USD");
        assertCardJournalsBalanced(id);
    }

    @Test
    @DisplayName("15d (D1a): refunds keyed on the reversal — a retry is a repeat; another key is a new refund, up to the captured amount")
    void refundKeyedOnReversal() {
        UUID id = account("500.00");
        BigDecimal before = balance(id);
        accountService.cardDebit(id, new CardDebitRequest("CARD-RK-1", new BigDecimal("100.00"), "USD", true), "it");

        CardHoldResult a = accountService.releaseCardHold(id, "CARD-RK-1",
                new CardReleaseRequest(new BigDecimal("40.00"), "USD", "REV-RK-a"), "it");
        assertThat(a.approved()).isTrue();
        assertThat(a.status()).isEqualTo("CAPTURED");   // partly refunded: still CAPTURED
        assertThat(a.refund().reference()).isEqualTo("REV-RK-a");
        assertThat(a.refund().repeat()).isFalse();
        CardHoldResult retry = accountService.releaseCardHold(id, "CARD-RK-1",
                new CardReleaseRequest(new BigDecimal("40.00"), "USD", "REV-RK-a"), "it");
        assertThat(retry.approved()).isTrue();
        assertThat(retry.refund().repeat()).isTrue();
        assertThat(retry.refund().amount()).isEqualByComparingTo("40.00");

        CardHoldResult b = accountService.releaseCardHold(id, "CARD-RK-1",
                new CardReleaseRequest(new BigDecimal("40.00"), "USD", "REV-RK-b"), "it");
        assertThat(b.approved()).as(b.reason()).isTrue();
        assertThat(b.refundedAmount()).isEqualByComparingTo("80.00");
        CardHoldResult tooMuch = accountService.releaseCardHold(id, "CARD-RK-1",
                new CardReleaseRequest(new BigDecimal("20.01"), "USD", "REV-RK-c"), "it");
        assertThat(tooMuch.approved()).isFalse();
        assertThat(tooMuch.reason()).isEqualTo("AMOUNT_EXCEEDS_CAPTURED");
        assertThat(tooMuch.refund()).isNull();
        CardHoldResult rest = accountService.releaseCardHold(id, "CARD-RK-1",
                new CardReleaseRequest(new BigDecimal("20.00"), "USD", "REV-RK-c"), "it");
        assertThat(rest.status()).isEqualTo("REFUNDED");
        assertThat(balance(id)).isEqualByComparingTo(before);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM card_hold_refunds r JOIN account_holds h ON h.id = r.hold_id "
                + "WHERE h.external_reference = 'CARD-RK-1'", Integer.class)).isEqualTo(3);
        assertCardJournalsBalanced(id);
    }

    @Test
    @DisplayName("15d (D1a): two partial refunds summing to the capture reverse interchange and fees exactly (cumulative pro rata)")
    void twoPartials_reverseFeesExactly() {
        UUID id = account("500.00");
        hold(id, "CARD-F-10", "100.00");
        captureWithFees(id, "CARD-F-10", "100.00", "USD", "1.50", CardInterchangeDirection.EARNED, "0.13");

        CardHoldResult a = accountService.releaseCardHold(id, "CARD-F-10",
                new CardReleaseRequest(new BigDecimal("33.33"), "USD", "REV-F-10a"), "it");
        CardHoldResult b = accountService.releaseCardHold(id, "CARD-F-10",
                new CardReleaseRequest(new BigDecimal("66.67"), "USD", "REV-F-10b"), "it");

        assertThat(a.approved()).as(a.reason()).isTrue();
        assertThat(b.approved()).as(b.reason()).isTrue();
        assertThat(a.refund().interchangeReversed()).isEqualByComparingTo("0.50");   // 0.49995 → 0.50
        assertThat(a.refund().schemeFeeReversed()).isEqualByComparingTo("0.04");
        // The second share is what is left of the cumulative pro rata (full refund → the posted figure).
        assertThat(b.refund().interchangeReversed()).isEqualByComparingTo("1.00");
        assertThat(b.refund().schemeFeeReversed()).isEqualByComparingTo("0.09");
        assertThat(b.interchangeReversed()).isEqualByComparingTo("1.50");            // running totals
        assertThat(b.schemeFeeReversed()).isEqualByComparingTo("0.13");
        assertThat(b.status()).isEqualTo("REFUNDED");
        for (String gl : new String[]{"2300", "4005", "5006"}) {
            assertThat(net(id, "CARD-F-10", gl)).as(gl).isEqualByComparingTo("0");
        }
        assertThat(accountService.releaseCardHold(id, "CARD-F-10",
                new CardReleaseRequest(new BigDecimal("0.01"), "USD", "REV-F-10c"), "it").reason())
                .isEqualTo("AMOUNT_EXCEEDS_CAPTURED");
        assertBalancedPerCurrency(id);
    }

    @Test
    @DisplayName("15d (D1a): fees reverse cumulatively — three refunds of 1/3 add up to the posted 0.10 (not 3 × 0.03)")
    void thirds_noRoundingDrift() {
        UUID id = account("500.00");
        hold(id, "CARD-F-11", "30.00");
        captureWithFees(id, "CARD-F-11", "30.00", "USD", "0.10", CardInterchangeDirection.EARNED, "0.10");
        for (String key : new String[]{"REV-F-11a", "REV-F-11b", "REV-F-11c"}) {
            assertThat(accountService.releaseCardHold(id, "CARD-F-11",
                    new CardReleaseRequest(new BigDecimal("10.00"), "USD", key), "it").approved()).isTrue();
        }
        assertThat(jdbc.queryForList("SELECT r.interchange_reversed FROM card_hold_refunds r JOIN account_holds h ON h.id = r.hold_id "
                + "WHERE h.external_reference = 'CARD-F-11' ORDER BY r.created_at", BigDecimal.class))
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("0.03"), new BigDecimal("0.04"), new BigDecimal("0.03"));
        for (String gl : new String[]{"2300", "4005", "5006"}) {
            assertThat(net(id, "CARD-F-11", gl)).as(gl).isEqualByComparingTo("0");
        }
        assertBalancedPerCurrency(id);
    }

    @Test
    @DisplayName("15d (D1a): a hold refunded before V70 (backfilled row, LEGACY- key) is refunded further, and its keyless retry stays a repeat")
    void legacyRefundedHold_refundsFurther() {
        UUID id = account("500.00");
        BigDecimal before = balance(id);
        accountService.cardDebit(id, new CardDebitRequest("CARD-LG-1", new BigDecimal("100.00"), "USD", true), "it");
        // As the pre-V70 code left a keyless partial refund of 30.00 (status REFUNDED), plus the row V70's backfill writes.
        assertThat(accountService.releaseCardHold(id, "CARD-LG-1",
                new CardReleaseRequest(new BigDecimal("30.00"), "USD", null), "it").approved()).isTrue();
        UUID holdId = jdbc.queryForObject("SELECT id FROM account_holds WHERE external_reference = 'CARD-LG-1'", UUID.class);
        jdbc.update("DELETE FROM card_hold_refunds WHERE hold_id = ?", holdId);
        jdbc.update("UPDATE account_holds SET status = 'REFUNDED', refund_reference = NULL WHERE id = ?", holdId);
        jdbc.update("""
                INSERT INTO card_hold_refunds (hold_id, refund_reference, amount, interchange_reversed, scheme_fee_reversed,
                                               created_by, created_at)
                SELECT h.id, COALESCE(h.refund_reference, 'LEGACY-' || h.id), h.refunded_amount,
                       h.interchange_reversed, h.scheme_fee_reversed, h.released_by, COALESCE(h.released_at, now())
                FROM account_holds h
                WHERE h.id = ? AND h.status = 'REFUNDED' AND h.refunded_amount IS NOT NULL AND h.refunded_amount > 0
                ON CONFLICT (refund_reference) DO NOTHING""", holdId);

        CardHoldResult retry = accountService.releaseCardHold(id, "CARD-LG-1",
                new CardReleaseRequest(new BigDecimal("30.00"), "USD", null), "it");
        assertThat(retry.approved()).isTrue();
        assertThat(retry.refund().repeat()).isTrue();
        CardHoldResult more = accountService.releaseCardHold(id, "CARD-LG-1",
                new CardReleaseRequest(new BigDecimal("70.00"), "USD", "REV-LG-2"), "it");
        assertThat(more.approved()).as(more.reason()).isTrue();
        assertThat(more.refundedAmount()).isEqualByComparingTo("100.00");
        assertThat(more.status()).isEqualTo("REFUNDED");
        assertThat(balance(id)).isEqualByComparingTo(before);
        assertCardJournalsBalanced(id);
    }

    @Test
    @DisplayName("15d (D1a): refunds racing on one debit are serialised by the account lock — their total never passes the capture")
    void concurrentRefunds_neverExceedCapture() throws Exception {
        UUID id = account("500.00");
        BigDecimal before = balance(id);
        accountService.cardDebit(id, new CardDebitRequest("CARD-CC-1", new BigDecimal("100.00"), "USD", true), "it");

        int n = 6;   // six reversals of 30.00 against a 100.00 debit: three fit
        var pool = java.util.concurrent.Executors.newFixedThreadPool(n);
        var start = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<CardHoldResult>> results = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) {
            String key = "REV-CC-" + i;
            results.add(pool.submit(() -> {
                start.await();
                return accountService.releaseCardHold(id, "CARD-CC-1",
                        new CardReleaseRequest(new BigDecimal("30.00"), "USD", key), "it");
            }));
        }
        start.countDown();
        int approved = 0;
        for (var f : results) {
            CardHoldResult r = f.get(60, java.util.concurrent.TimeUnit.SECONDS);
            if (r.approved()) approved++;
            else assertThat(r.reason()).isEqualTo("AMOUNT_EXCEEDS_CAPTURED");
        }
        pool.shutdown();

        assertThat(approved).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT refunded_amount FROM account_holds WHERE external_reference = 'CARD-CC-1'",
                BigDecimal.class)).isEqualByComparingTo("90.00");
        assertThat(jdbc.queryForObject("SELECT SUM(r.amount) FROM card_hold_refunds r JOIN account_holds h ON h.id = r.hold_id "
                + "WHERE h.external_reference = 'CARD-CC-1'", BigDecimal.class)).isEqualByComparingTo("90.00");
        assertThat(balance(id)).isEqualByComparingTo(before.subtract(new BigDecimal("10.00")));
        assertCardJournalsBalanced(id);
    }

    @Test
    @DisplayName("a reversal that arrives before its debit leaves a tombstone: the late debit or hold is refused")
    void releaseBeforeDebit_tombstone() {
        UUID id = account("500.00");
        BigDecimal before = balance(id);
        CardHoldResult early = accountService.releaseCardHold(id, "CARD-TS-1",
                new CardReleaseRequest(new BigDecimal("80.00"), "USD", null), "it");
        assertThat(early.reason()).isEqualTo("HOLD_NOT_FOUND");

        assertThat(accountService.cardDebit(id,
                new CardDebitRequest("CARD-TS-1", new BigDecimal("80.00"), "USD", true), "it").approved()).isFalse();
        assertThat(accountService.placeCardHold(id,
                new CardHoldRequest("CARD-TS-1", new BigDecimal("80.00"), "USD"), "it").reason()).isEqualTo("HOLD_RELEASED");
        assertThat(balance(id)).isEqualByComparingTo(before);
        assertThat(cardJournalLines(id)).isZero();
    }

    @Test
    @DisplayName("a reversal after clearing refunds the cleared amount")
    void releaseAfterCapture_refunds() {
        UUID id = account("500.00");
        BigDecimal before = balance(id);
        hold(id, "CARD-RC-1", "100.00");
        capture(id, "CARD-RC-1", "80.00");
        assertThat(accountService.releaseCardHold(id, "CARD-RC-1", "it").status()).isEqualTo("REFUNDED");
        assertThat(balance(id)).isEqualByComparingTo(before);
        assertCardJournalsBalanced(id);
    }

    @Test
    @DisplayName("with 2300 unmapped the clearing is rejected and nothing changes (no unposted debit)")
    void unmappedActivity_rejects() {
        UUID id = account("500.00");
        BigDecimal before = balance(id);
        hold(id, "CARD-U-1", "100.00");
        UUID glAccount = jdbc.queryForObject(
                "SELECT gl_account_id FROM financial_activity_accounts WHERE financial_activity = 'LIABILITY_CARD_SETTLEMENT'",
                UUID.class);
        jdbc.update("DELETE FROM financial_activity_accounts WHERE financial_activity = 'LIABILITY_CARD_SETTLEMENT'");
        try {
            assertThatThrownBy(() -> capture(id, "CARD-U-1", "100.00"))
                    .isInstanceOf(CbaException.class).hasMessageContaining("LIABILITY_CARD_SETTLEMENT");
        } finally {
            jdbc.update("INSERT INTO financial_activity_accounts (financial_activity, gl_account_id) "
                    + "VALUES ('LIABILITY_CARD_SETTLEMENT', ?)", glAccount);
        }
        assertThat(balance(id)).isEqualByComparingTo(before);
        assertThat(holdStatus("CARD-U-1")).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("CoB hold expiry: ACTIVE holds past their date become EXPIRED; live and captured holds stay")
    void holdExpiryJob() throws Exception {
        UUID id = account("500.00");
        hold(id, "CARD-EX-1", "50.00");
        hold(id, "CARD-EX-2", "50.00");
        hold(id, "CARD-EX-3", "50.00");
        capture(id, "CARD-EX-3", "50.00");
        jdbc.update("UPDATE account_holds SET expiry_date = CURRENT_DATE - 1 WHERE external_reference IN ('CARD-EX-1','CARD-EX-3')");

        var execution = jobLauncher.run(holdExpiryJob, CobJobDefinition.parameters(BankTime.today()));

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(holdStatus("CARD-EX-1")).isEqualTo("EXPIRED");
        assertThat(holdStatus("CARD-EX-2")).isEqualTo("ACTIVE");
        assertThat(holdStatus("CARD-EX-3")).isEqualTo("CAPTURED");
    }

    @Test
    @DisplayName("over HTTP: capture and card-debits return the ApiResponse envelope")
    void http() throws Exception {
        UUID id = account("500.00");
        hold(id, "CARD-H-1", "120.50");
        ResponseEntity<String> captured = rest.postForEntity("/api/v1/accounts/" + id + "/card-holds/CARD-H-1/capture",
                Map.of("amount", 120.50, "currencyCode", "USD"), String.class);
        assertThat(captured.getStatusCode().value()).as(captured.getBody()).isEqualTo(200);
        JsonNode data = json.readTree(captured.getBody()).get("data");
        assertThat(data.get("status").asText()).isEqualTo("CAPTURED");

        ResponseEntity<String> debited = rest.postForEntity("/api/v1/accounts/" + id + "/card-debits",
                Map.of("reference", "CARD-H-2", "amount", 20, "currencyCode", "USD", "cashWithdrawal", true), String.class);
        assertThat(json.readTree(debited.getBody()).get("data").get("approved").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("only CARD_SERVICE (and ADMIN) may clear or debit: TELLER and CUSTOMER are refused")
    void roles() {
        UUID id = account("100.00");
        hold(id, "CARD-S-1", "10.00");
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("svc", null, "ROLE_CARD_SERVICE"));
        assertThat(accountController.captureCardHold(id, "CARD-S-1",
                new CardCaptureRequest(new BigDecimal("10.00"), "USD"), null).getBody().data().approved()).isTrue();
        for (String role : new String[]{"ROLE_TELLER", "ROLE_CUSTOMER"}) {
            SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("x", null, role));
            assertThatThrownBy(() -> accountController.cardDebit(id,
                    new CardDebitRequest("CARD-S-2", new BigDecimal("1.00"), "USD", false), null))
                    .as(role).isInstanceOf(AccessDeniedException.class);
        }
    }

    // ── Interchange and scheme fees (backlog 15b) ─────────────────────────────

    private CardHoldResult captureWithFees(UUID id, String ref, String amount, String ccy, String interchange,
                                           CardInterchangeDirection direction, String fee) {
        return accountService.captureCardHold(id, ref, new CardCaptureRequest(new BigDecimal(amount), ccy,
                interchange == null ? null : new BigDecimal(interchange), direction,
                fee == null ? null : new BigDecimal(fee), "VISA"), "it");
    }

    /** Net (debits − credits) of one GL account on the card journals with this reference. */
    private BigDecimal net(UUID account, String reference, String glCode) {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(CASE WHEN je.entry_type = 'DEBIT' THEN je.amount ELSE -je.amount END), 0)
                FROM journal_entries je JOIN gl_accounts g ON g.id = je.gl_account_id
                WHERE je.entity_type = 'CARD' AND je.entity_id = ? AND je.reference_number = ? AND g.gl_code = ?""",
                BigDecimal.class, account, reference, glCode);
    }

    /** Every currency of the account's card journals balances on its own. */
    private void assertBalancedPerCurrency(UUID account) {
        List<BigDecimal> nets = jdbc.queryForList("""
                SELECT SUM(CASE WHEN entry_type = 'DEBIT' THEN amount ELSE -amount END)
                FROM journal_entries WHERE entity_type = 'CARD' AND entity_id = ? GROUP BY currency_code""",
                BigDecimal.class, account);
        assertThat(nets).isNotEmpty().allSatisfy(n -> assertThat(n).isEqualByComparingTo("0"));
    }

    @Test
    @DisplayName("15b: clearing with interchange + fees posts gross — DR 2300 / CR 4005, DR 5006 / CR 2300; trial balance balanced")
    void capture_withInterchangeAndFees_postsGross() {
        UUID id = account("500.00");
        hold(id, "CARD-F-1", "100.00");

        CardHoldResult r = captureWithFees(id, "CARD-F-1", "100.00", "USD", "1.50", CardInterchangeDirection.EARNED, "0.13");

        assertThat(r.approved()).as(r.reason()).isTrue();
        assertThat(r.interchangeAmount()).isEqualByComparingTo("1.50");
        assertThat(r.interchangeDirection()).isEqualTo("EARNED");
        assertThat(r.schemeFeeAmount()).isEqualByComparingTo("0.13");
        assertThat(lines(id, "CARD-F-1")).contains("CREDIT 2300 100.0000 USD", "DEBIT 2300 1.5000 USD",
                "CREDIT 4005 1.5000 USD", "DEBIT 5006 0.1300 USD", "CREDIT 2300 0.1300 USD");
        // What the bank owes the scheme for this purchase: 100.00 − 1.50 + 0.13.
        assertThat(net(id, "CARD-F-1", "2300")).isEqualByComparingTo("-98.63");
        assertThat(jdbc.queryForObject("SELECT card_scheme FROM account_holds WHERE account_id = ? AND external_reference = 'CARD-F-1'",
                String.class, id)).isEqualTo("VISA");
        assertBalancedPerCurrency(id);
        LocalDate today = BankTime.today();
        var tb = glAccountingService.getTrialBalance(today, today);
        assertThat(tb.currencies()).allSatisfy(c -> assertThat(c.balanced()).as(c.currencyCode()).isTrue());
        assertThat(tb.balanced()).isTrue();
    }

    @Test
    @DisplayName("15b: a repeated capture with other fee figures posts nothing more and returns the first figures")
    void capture_repeat_returnsStoredFigures() {
        UUID id = account("500.00");
        hold(id, "CARD-F-2", "100.00");
        captureWithFees(id, "CARD-F-2", "100.00", "USD", "1.50", CardInterchangeDirection.EARNED, "0.13");
        long linesBefore = cardJournalLines(id);

        CardHoldResult again = captureWithFees(id, "CARD-F-2", "100.00", "USD", "2.00", CardInterchangeDirection.EARNED, "0.20");

        assertThat(again.approved()).isTrue();
        assertThat(again.interchangeAmount()).isEqualByComparingTo("1.50");
        assertThat(again.schemeFeeAmount()).isEqualByComparingTo("0.13");
        assertThat(cardJournalLines(id)).isEqualTo(linesBefore);
    }

    @Test
    @DisplayName("15b: bad fee figures decline (INVALID_CARD_FEES) and post nothing — the hold stays live")
    void capture_invalidFees_declined() {
        UUID id = account("500.00");
        hold(id, "CARD-F-3", "100.00");
        String[][] bad = {
                {"0.125", "EARNED", "0.10"},   // more decimals than USD has
                {"-1.00", "EARNED", "0.10"},   // negative
                {"1.00", null, "0.10"},        // interchange without a direction
                {"100.01", "EARNED", "0"},     // more than the transaction
                {"1.00", "EARNED", "-0.01"}};
        for (String[] b : bad) {
            CardHoldResult r = captureWithFees(id, "CARD-F-3", "100.00", "USD", b[0],
                    b[1] == null ? null : CardInterchangeDirection.valueOf(b[1]), b[2]);
            assertThat(r.approved()).as(String.join(",", java.util.Arrays.asList(b))).isFalse();
            assertThat(r.reason()).isEqualTo("INVALID_CARD_FEES");
        }
        assertThat(holdStatus("CARD-F-3")).isEqualTo("ACTIVE");
        assertThat(cardJournalLines(id)).isZero();
    }

    @Test
    @DisplayName("15b: a capture without fees needs none of the new GL mappings (15a behaviour)")
    void capture_noFees_withoutNewMappings() {
        UUID id = account("500.00");
        hold(id, "CARD-F-4", "100.00");
        List<Map<String, Object>> saved = jdbc.queryForList("SELECT financial_activity, gl_account_id FROM financial_activity_accounts "
                + "WHERE financial_activity IN ('INCOME_CARD_INTERCHANGE','EXPENSE_CARD_SCHEME_FEES','EXPENSE_CARD_INTERCHANGE')");
        jdbc.update("DELETE FROM financial_activity_accounts WHERE financial_activity IN "
                + "('INCOME_CARD_INTERCHANGE','EXPENSE_CARD_SCHEME_FEES','EXPENSE_CARD_INTERCHANGE')");
        try {
            assertThat(capture(id, "CARD-F-4", "100.00").approved()).isTrue();
        } finally {
            saved.forEach(m -> jdbc.update("INSERT INTO financial_activity_accounts (financial_activity, gl_account_id) VALUES (?, ?)",
                    m.get("financial_activity"), m.get("gl_account_id")));
        }
        assertThat(lines(id, "CARD-F-4")).contains("CREDIT 2300 100.0000 USD").hasSize(2);
    }

    @Test
    @DisplayName("15b: interchange with its income account unmapped is rejected; nothing moves")
    void capture_feesWithUnmappedActivity_rejects() {
        UUID id = account("500.00");
        BigDecimal before = balance(id);
        hold(id, "CARD-F-5", "100.00");
        UUID gl = jdbc.queryForObject("SELECT gl_account_id FROM financial_activity_accounts "
                + "WHERE financial_activity = 'INCOME_CARD_INTERCHANGE'", UUID.class);
        jdbc.update("DELETE FROM financial_activity_accounts WHERE financial_activity = 'INCOME_CARD_INTERCHANGE'");
        try {
            assertThatThrownBy(() -> captureWithFees(id, "CARD-F-5", "100.00", "USD", "1.50",
                    CardInterchangeDirection.EARNED, "0.13"))
                    .isInstanceOf(CbaException.class).hasMessageContaining("INCOME_CARD_INTERCHANGE");
        } finally {
            jdbc.update("INSERT INTO financial_activity_accounts (financial_activity, gl_account_id) "
                    + "VALUES ('INCOME_CARD_INTERCHANGE', ?)", gl);
        }
        assertThat(balance(id)).isEqualByComparingTo(before);
        assertThat(holdStatus("CARD-F-5")).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("15b: foreign-currency interchange is booked in the functional currency through the FX position (IAS 21 §21)")
    void foreignCurrency_interchange_throughFxPosition() {
        String functional = jdbc.queryForObject(
                "SELECT string_value FROM global_configurations WHERE name = 'functional-currency'", String.class);
        assertThat(functional).isEqualTo("USD");
        UUID id = account("5000.00", "KES");
        assertThat(accountService.placeCardHold(id, new CardHoldRequest("CARD-F-6", new BigDecimal("1000.00"), "KES"), "it")
                .approved()).isTrue();

        CardHoldResult r = captureWithFees(id, "CARD-F-6", "1000.00", "KES", "15.00", CardInterchangeDirection.EARNED, "2.00");

        assertThat(r.approved()).as(r.reason()).isTrue();
        List<String> journal = lines(id, "CARD-F-6");
        assertThat(journal).contains("CREDIT 2300 1000.0000 KES", "DEBIT 2300 15.0000 KES", "CREDIT 2300 2.0000 KES",
                "CREDIT 1200 15.0000 KES", "DEBIT 1200 2.0000 KES");
        assertThat(journal).anyMatch(l -> l.startsWith("CREDIT 4005 ") && l.endsWith(" USD"))
                .anyMatch(l -> l.startsWith("DEBIT 5006 ") && l.endsWith(" USD"))
                .noneMatch(l -> (l.contains(" 4005 ") || l.contains(" 5006 ")) && l.endsWith(" KES"));
        assertBalancedPerCurrency(id);
    }

    @Test
    @DisplayName("15b: ATM cash 0200 posts the interchange the bank pays — DR 5007 / CR 2300 — and fees")
    void atmDebit_interchangePaid() {
        UUID id = account("500.00");
        CardHoldResult r = accountService.cardDebit(id, new CardDebitRequest("CARD-F-7", new BigDecimal("50.00"), "USD",
                true, new BigDecimal("0.50"), CardInterchangeDirection.PAID, new BigDecimal("0.07"), "VISA"), "it");

        assertThat(r.approved()).as(r.reason()).isTrue();
        assertThat(r.interchangeDirection()).isEqualTo("PAID");
        assertThat(lines(id, "CARD-F-7")).contains("CREDIT 2300 50.0000 USD", "DEBIT 5007 0.5000 USD",
                "CREDIT 2300 0.5000 USD", "DEBIT 5006 0.0700 USD", "CREDIT 2300 0.0700 USD");
        assertThat(net(id, "CARD-F-7", "2300")).isEqualByComparingTo("-50.57");
        assertBalancedPerCurrency(id);
    }

    @Test
    @DisplayName("15b: a full refund reverses interchange and fees exactly — 2300, 4005 and 5006 net to zero")
    void fullRefund_reversesFeesExactly() {
        UUID id = account("500.00");
        hold(id, "CARD-F-8", "100.00");
        captureWithFees(id, "CARD-F-8", "100.00", "USD", "1.50", CardInterchangeDirection.EARNED, "0.13");

        CardHoldResult r = accountService.releaseCardHold(id, "CARD-F-8",
                new CardReleaseRequest(new BigDecimal("100.00"), "USD", "REV-F-8"), "it");

        assertThat(r.approved()).as(r.reason()).isTrue();
        assertThat(r.interchangeReversed()).isEqualByComparingTo("1.50");
        assertThat(r.schemeFeeReversed()).isEqualByComparingTo("0.13");
        for (String gl : new String[]{"2300", "4005", "5006"}) {
            assertThat(net(id, "CARD-F-8", gl)).as(gl).isEqualByComparingTo("0");
        }
        assertBalancedPerCurrency(id);
    }

    @Test
    @DisplayName("15b: a partial refund reverses interchange and fees in proportion (40/100 → 0.60 and 0.05, HALF_UP)")
    void partialRefund_prorata() {
        UUID id = account("500.00");
        hold(id, "CARD-F-9", "100.00");
        captureWithFees(id, "CARD-F-9", "100.00", "USD", "1.50", CardInterchangeDirection.EARNED, "0.13");

        CardHoldResult r = accountService.releaseCardHold(id, "CARD-F-9",
                new CardReleaseRequest(new BigDecimal("40.00"), "USD", "REV-F-9"), "it");

        assertThat(r.approved()).as(r.reason()).isTrue();
        assertThat(r.interchangeReversed()).isEqualByComparingTo("0.60");
        assertThat(r.schemeFeeReversed()).isEqualByComparingTo("0.05");
        assertThat(net(id, "CARD-F-9", "4005")).isEqualByComparingTo("-0.90");
        assertThat(net(id, "CARD-F-9", "5006")).isEqualByComparingTo("0.08");
        // 98.63 owed at clearing, 39.45 back at the refund (40.00 − 0.60 + 0.05).
        assertThat(net(id, "CARD-F-9", "2300")).isEqualByComparingTo("-59.18");

        CardHoldResult repeat = accountService.releaseCardHold(id, "CARD-F-9",
                new CardReleaseRequest(new BigDecimal("40.00"), "USD", "REV-F-9"), "it");
        assertThat(repeat.approved()).isTrue();
        assertThat(repeat.interchangeReversed()).isEqualByComparingTo("0.60");
        assertBalancedPerCurrency(id);
    }
}
