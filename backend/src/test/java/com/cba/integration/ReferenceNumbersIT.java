package com.cba.integration;

import com.cba.account.AccountService;
import com.cba.account.dto.TransactionResponse;
import com.cba.bulkimport.BulkImportResult;
import com.cba.bulkimport.BulkImportService;
import com.cba.fraud.FraudAlertService;
import com.cba.payment.PaymentService;
import com.cba.payment.dto.PaymentResponse;
import com.cba.payment.dto.TransferRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Business references come from database sequences (2.1, cont. 104). Before, they were built from
 * the clock in milliseconds, an in-memory counter or a few random characters, so a tight loop
 * (bulk import, the nightly standing orders), two threads in the same millisecond or a restart
 * gave a duplicate — a unique-constraint failure on customers, loans, payments and fraud cases.
 */
@DisplayName("References — never repeat under bulk import, concurrency or a restart")
class ReferenceNumbersIT extends AbstractIntegrationTest {

    static final UUID DEMO_CUSTOMER = UUID.fromString("30000000-0000-0000-0000-000000000001");
    static final UUID SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");
    static final UUID USD_LOAN_PRODUCT = UUID.fromString("20000000-0000-0000-0000-000000000001");

    /** Below Hikari's default pool of 10: the after-commit listeners need connections too. */
    static final int THREADS = 6;

    @Autowired JdbcTemplate jdbc;
    @Autowired BulkImportService bulkImport;
    @Autowired PaymentService payments;
    @Autowired AccountService accounts;
    @Autowired FraudAlertService fraud;

    private UUID account(String balance) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', ?, 'USD', DATE '2025-01-01', 'reference-numbers-it')""",
                id, "RN-" + id.toString().substring(0, 8), DEMO_CUSTOMER, SAVINGS_PRODUCT, new BigDecimal(balance));
        return id;
    }

    private static MockMultipartFile csv(String name, StringBuilder body) {
        return new MockMultipartFile("file", name, "text/csv", body.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static <T> List<T> runConcurrently(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        try {
            List<T> out = new ArrayList<>();
            for (Future<T> f : pool.invokeAll(tasks)) out.add(f.get());
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("bulk import of 200 customers and 50 loans: every row succeeds, every number distinct")
    void bulkImport() throws Exception {
        Timestamp start = jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class);
        String run = UUID.randomUUID().toString().substring(0, 8);
        StringBuilder customers = new StringBuilder("firstName,lastName,email\n");
        for (int i = 0; i < 200; i++) {
            customers.append("Ada").append(i).append(",Ref").append(run)
                    .append(",ref-").append(run).append('-').append(i).append("@example.test\n");
        }
        BulkImportResult c = bulkImport.importCustomers(csv("customers.csv", customers), null);
        assertThat(c.failureCount()).as(c.toString()).isZero();
        assertThat(c.successCount()).isEqualTo(200);

        List<String> customerNumbers = jdbc.queryForList(
                "SELECT external_id FROM customers WHERE created_at >= ?", String.class, start);
        assertThat(customerNumbers).hasSizeGreaterThanOrEqualTo(200).doesNotHaveDuplicates()
                .allMatch(n -> n.matches("CUST-\\d{6,}"))
                // V74 starts the sequence after the demo rows: never CUST-000001..3 again.
                .doesNotContain("CUST-000001", "CUST-000002", "CUST-000003");

        UUID linked = account("100.00");
        StringBuilder loans = new StringBuilder("customerId,productId,principalAmount,linkedAccountId,termMonths\n");
        for (int i = 0; i < 50; i++) {
            loans.append(DEMO_CUSTOMER).append(',').append(USD_LOAN_PRODUCT).append(",500.00,")
                    .append(linked).append(",6\n");
        }
        BulkImportResult l = bulkImport.importLoans(csv("loans.csv", loans), null);
        assertThat(l.failureCount()).as(l.toString()).isZero();
        assertThat(l.successCount()).isEqualTo(50);

        List<String> loanNumbers = jdbc.queryForList(
                "SELECT loan_account_number FROM loans WHERE linked_account_id = ?", String.class, linked);
        assertThat(loanNumbers).hasSize(50).doesNotHaveDuplicates()
                .allMatch(n -> n.matches("001-LN-\\d{7,}"))
                .doesNotContain("001-LN-0000001");
    }

    @Test
    @DisplayName("120 transfers and 120 deposits from 6 threads at once: all succeed, references distinct")
    void concurrentPaymentsAndDeposits() throws Exception {
        List<Callable<PaymentResponse>> transfers = new ArrayList<>();
        List<Callable<TransactionResponse>> deposits = new ArrayList<>();
        for (int t = 0; t < THREADS; t++) {
            UUID from = account("1000.00");
            UUID to = account("0.00");
            for (int i = 0; i < 20; i++) {
                transfers.add(() -> payments.transfer(
                        new TransferRequest(from, to, new BigDecimal("1.00"), "reference-numbers-it", null),
                        "reference-numbers-it"));
                deposits.add(() -> accounts.deposit(to, new BigDecimal("2.00"), "reference-numbers-it",
                        "reference-numbers-it"));
            }
        }

        Set<String> paymentRefs = new HashSet<>();
        runConcurrently(transfers).forEach(p -> paymentRefs.add(p.referenceNumber()));
        assertThat(paymentRefs).hasSize(120).allMatch(r -> r.matches("PAY-\\d{6,}")).doesNotContain("PAY-000001");

        Set<String> depositRefs = new HashSet<>();
        runConcurrently(deposits).forEach(d -> depositRefs.add(d.referenceNumber()));
        assertThat(depositRefs).hasSize(120).allMatch(r -> r.matches("TXN-\\d{8,}"));
    }

    @Test
    @DisplayName("a fraud case number already issued (an earlier run of the application) is never issued again")
    void fraudCaseNumbersSurviveARestart() {
        // What the old in-memory counter issued in an earlier run: CASE-001000 onwards, from 1000 at every start.
        for (int n = 1000; n <= 1100; n++) {
            jdbc.update("""
                    INSERT INTO fraud_cases (id, case_number, title, status, risk_level)
                    VALUES (gen_random_uuid(), ?, 'earlier run', 'OPEN', 'LOW')
                    ON CONFLICT (case_number) DO NOTHING""", String.format("CASE-%06d", n));
        }
        Set<String> issued = new HashSet<>();
        for (int i = 0; i < 5; i++) {
            issued.add(fraud.createCase("reference-numbers-it " + i, null, "LOW", null).getCaseNumber());
        }
        assertThat(issued).hasSize(5).allMatch(r -> r.matches("CASE-\\d{6,}"));
    }
}
