package com.cba.common;


import com.cba.common.time.BankTime;
import com.cba.account.AccountRepository;
import com.cba.account.AccountStatus;
import com.cba.account.AccountType;
import com.cba.account.TransactionRepository;
import com.cba.accounting.FunctionalCurrency;
import com.cba.common.exception.CbaException;
import com.cba.common.response.ApiResponse;
import com.cba.customer.CustomerRepository;
import com.cba.customer.KycStatus;
import com.cba.loan.LoanRepaymentScheduleRepository;
import com.cba.loan.LoanRepository;
import com.cba.loan.LoanStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Currency;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * Dashboard KPIs and analytics.
 *
 * <p>Counts are for the whole bank; <b>money is per currency</b> (C.2). A sum of naira and dollars
 * is not an amount in any currency (IAS 21 §21, §39 add foreign amounts only after translating
 * each at a rate), so every amount is grouped by currency — the bank's own currency
 * ({@link FunctionalCurrency}) first, then alphabetical. The translated total lives in the GL,
 * revalued nightly at the closing rate, not here.
 */
@RestController
@RequestMapping("/api/v1/dashboard")
@Tag(name = "Dashboard", description = "Real-time KPI and analytics endpoints")
public class DashboardController {

    private final CustomerRepository               customerRepo;
    private final LoanRepository                   loanRepo;
    private final AccountRepository                accountRepo;
    private final TransactionRepository            transactionRepo;
    private final LoanRepaymentScheduleRepository  scheduleRepo;
    private final FunctionalCurrency               functionalCurrency;

    public DashboardController(CustomerRepository customerRepo,
                               LoanRepository loanRepo,
                               AccountRepository accountRepo,
                               TransactionRepository transactionRepo,
                               LoanRepaymentScheduleRepository scheduleRepo,
                               FunctionalCurrency functionalCurrency) {
        this.customerRepo       = customerRepo;
        this.loanRepo           = loanRepo;
        this.accountRepo        = accountRepo;
        this.transactionRepo    = transactionRepo;
        this.scheduleRepo       = scheduleRepo;
        this.functionalCurrency = functionalCurrency;
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN','TELLER')")
    @Transactional(readOnly = true)
    @Operation(summary = "Dashboard KPIs — counters for the bank, deposit balances per currency")
    public ResponseEntity<ApiResponse<DashboardKpiResponse>> getKpis() {

        LocalDate today = BankTime.today();

        long totalCustomers    = customerRepo.count();
        long kycPending        = customerRepo.countByKycStatus(KycStatus.PENDING_KYC);
        long activeLoans       = loanRepo.countByStatus(LoanStatus.ACTIVE)
                               + loanRepo.countByStatus(LoanStatus.IN_ARREARS)
                               + loanRepo.countByStatus(LoanStatus.DISBURSED);
        long loansInArrears    = loanRepo.countByStatus(LoanStatus.IN_ARREARS);
        long totalDeposits     = accountRepo.countByStatus(AccountStatus.ACTIVE);
        long todayTransactions = transactionRepo.countByValueDate(today);

        List<CurrencyBalance> depositBalances = depositRows().values().stream()
                .map(d -> new CurrencyBalance(d.currencyCode, d.total(), d.accounts()))
                .toList();

        var kpis = new DashboardKpiResponse(
                totalCustomers,
                kycPending,
                activeLoans,
                loansInArrears,
                totalDeposits,
                depositBalances,
                todayTransactions
        );

        return ResponseEntity.ok(ApiResponse.ok(kpis));
    }

    @GetMapping("/analytics/loans")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER')")
    @Transactional(readOnly = true)
    @Operation(summary = "Loan portfolio aging breakdown by overdue bucket")
    public ResponseEntity<ApiResponse<LoanPortfolioResponse>> getLoanPortfolio() {

        LocalDate today = BankTime.today();

        // Active loans with no overdue installments = "current"
        long totalActive = loanRepo.countByStatus(LoanStatus.ACTIVE)
                         + loanRepo.countByStatus(LoanStatus.DISBURSED);
        long inArrears   = loanRepo.countByStatus(LoanStatus.IN_ARREARS);
        long writtenOff  = loanRepo.countByStatus(LoanStatus.WRITTEN_OFF);
        long foreclosed  = loanRepo.countByStatus(LoanStatus.FORECLOSED);

        // Bucket IN_ARREARS loans by their oldest unsettled instalment (overdue_since), so
        // each loan lands in exactly one bucket
        LocalDate d30  = today.minusDays(30);
        LocalDate d60  = today.minusDays(60);
        LocalDate d90  = today.minusDays(90);

        // 1–30 days past due
        long bucket30  = loanRepo.countInArrearsOverdueSinceBetween(d30, today);
        // 31–60 days past due
        long bucket60  = loanRepo.countInArrearsOverdueSinceBetween(d60, d30);
        // 61–90 days past due
        long bucket90  = loanRepo.countInArrearsOverdueSinceBetween(d90, d60);
        // 90+ days past due
        long bucket90p = loanRepo.countInArrearsOverdueSinceBefore(d90);

        long total = totalActive + inArrears + writtenOff + foreclosed;
        if (total == 0) total = 1; // avoid division by zero

        double pctCurrent = round((double)(totalActive + bucket30) / total * 100);
        double pct30to60  = round((double) bucket60  / total * 100);
        double pct60to90  = round((double) bucket90  / total * 100);
        double pct90plus  = round((double)(bucket90p + writtenOff + foreclosed) / total * 100);

        var portfolio = new LoanPortfolioResponse(
                totalActive + inArrears + writtenOff + foreclosed,
                pctCurrent, pct30to60, pct60to90, pct90plus,
                totalActive, inArrears, writtenOff + foreclosed
        );

        return ResponseEntity.ok(ApiResponse.ok(portfolio));
    }

    @GetMapping("/analytics/deposits")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER')")
    @Transactional(readOnly = true)
    @Operation(summary = "Active deposit accounts by type; balances per currency")
    public ResponseEntity<ApiResponse<DepositAnalyticsResponse>> getDepositAnalytics() {

        LocalDate today      = BankTime.today();
        LocalDate monthStart = today.with(TemporalAdjusters.firstDayOfMonth());

        Map<String, DepositRow> rows = depositRows();
        long savingsCount  = rows.values().stream().mapToLong(d -> d.count(AccountType.SAVINGS)).sum();
        long checkingCount = rows.values().stream().mapToLong(d -> d.count(AccountType.CHECKING)).sum();
        long fixedCount    = rows.values().stream().mapToLong(d -> d.count(AccountType.FIXED_DEPOSIT)).sum();

        List<DepositBalances> balances = rows.values().stream()
                .map(d -> new DepositBalances(
                        d.currencyCode,
                        d.balance(AccountType.SAVINGS),
                        d.balance(AccountType.CHECKING),
                        d.balance(AccountType.FIXED_DEPOSIT),
                        d.total().divide(BigDecimal.valueOf(d.accounts()), digits(d.currencyCode), RoundingMode.HALF_UP),
                        d.accounts()))
                .toList();

        var response = new DepositAnalyticsResponse(
                savingsCount, checkingCount, fixedCount,
                accountRepo.countOpenedBetween(monthStart, today),
                balances
        );
        return ResponseEntity.ok(ApiResponse.ok(response));
    }

    @GetMapping("/analytics/repayments")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER')")
    @Transactional(readOnly = true)
    @Operation(summary = "Repayment collection this month — instalment counts; amounts and collection rate per currency")
    public ResponseEntity<ApiResponse<RepaymentAnalyticsResponse>> getRepaymentAnalytics() {

        LocalDate today      = BankTime.today();
        LocalDate monthStart = today.with(TemporalAdjusters.firstDayOfMonth());
        LocalDate monthEnd   = today.with(TemporalAdjusters.lastDayOfMonth());

        // currency → [amount due this month, collected this month, overdue balance]
        Map<String, BigDecimal[]> byCurrency = new TreeMap<>();
        for (Object[] row : scheduleRepo.sumDueAndCollectedByCurrencyBetween(monthStart, monthEnd)) {
            BigDecimal[] a = byCurrency.computeIfAbsent((String) row[0], c -> zeros());
            a[0] = (BigDecimal) row[1];
            a[1] = (BigDecimal) row[2];
        }
        for (Object[] row : scheduleRepo.sumOverdueBalanceByCurrency(today)) {
            byCurrency.computeIfAbsent((String) row[0], c -> zeros())[2] = (BigDecimal) row[1];
        }

        List<RepaymentAmounts> amounts = new ArrayList<>();
        byCurrency.forEach((ccy, a) -> {
            int scale = digits(ccy);
            // Within one currency only — the formula from before C.2, never across currencies
            double collectionRate = a[0].signum() == 0
                    ? 0.0
                    : a[1].multiply(BigDecimal.valueOf(100)).divide(a[0], 1, RoundingMode.HALF_UP).doubleValue();
            amounts.add(new RepaymentAmounts(ccy,
                    a[0].setScale(scale, RoundingMode.HALF_UP),
                    a[1].setScale(scale, RoundingMode.HALF_UP),
                    collectionRate,
                    a[2].setScale(scale, RoundingMode.HALF_UP)));
        });
        amounts.sort(bankCurrencyFirst(RepaymentAmounts::currencyCode));

        var response = new RepaymentAnalyticsResponse(
                scheduleRepo.countDueBetween(monthStart, monthEnd),
                scheduleRepo.countPaidBetween(monthStart, monthEnd),
                scheduleRepo.countOverdue(today),
                amounts
        );
        return ResponseEntity.ok(ApiResponse.ok(response));
    }

    // ── per-currency helpers ─────────────────────────────────────────────────

    /** Active accounts of one currency: count and balance per account type. */
    private static final class DepositRow {
        final String currencyCode;
        final Map<AccountType, Long> counts = new EnumMap<>(AccountType.class);
        final Map<AccountType, BigDecimal> balances = new EnumMap<>(AccountType.class);

        DepositRow(String currencyCode) { this.currencyCode = currencyCode; }

        long count(AccountType t)         { return counts.getOrDefault(t, 0L); }
        BigDecimal balance(AccountType t) { return balances.getOrDefault(t, BigDecimal.ZERO); }
        long accounts()                   { return counts.values().stream().mapToLong(Long::longValue).sum(); }
        BigDecimal total()                { return balances.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add); }
    }

    /** Active accounts per currency, the bank's currency first. */
    private Map<String, DepositRow> depositRows() {
        Map<String, DepositRow> rows = new TreeMap<>(bankCurrencyFirst(Function.identity()));
        for (Object[] row : accountRepo.countAndSumByCurrencyAndType()) {
            DepositRow d = rows.computeIfAbsent((String) row[0], DepositRow::new);
            d.counts.put((AccountType) row[1], (Long) row[2]);
            d.balances.put((AccountType) row[1], (BigDecimal) row[3]);
        }
        return rows;
    }

    /** The bank's currency first, then alphabetical — alphabetical only when it isn't configured. */
    private <T> Comparator<T> bankCurrencyFirst(Function<T, String> currency) {
        String bank;
        try {
            bank = functionalCurrency.get();
        } catch (CbaException notConfigured) {
            bank = null;
        }
        String first = bank;
        return Comparator.<T, Boolean>comparing(t -> !currency.apply(t).equals(first))
                .thenComparing(currency);
    }

    /** The currency's minor-unit digits (NGN 2, JPY 0, KWD 3); 2 for a code Java doesn't know. */
    private static int digits(String currencyCode) {
        if (currencyCode == null) return 2;
        try {
            int d = Currency.getInstance(currencyCode).getDefaultFractionDigits();
            return d < 0 ? 2 : d;
        } catch (IllegalArgumentException unknown) {
            return 2;
        }
    }

    private static BigDecimal[] zeros() {
        return new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO};
    }

    private double round(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    // ── responses ────────────────────────────────────────────────────────────

    public record DashboardKpiResponse(
            long totalCustomers,
            long kycPending,
            long activeLoans,
            long loansInArrears,
            long totalDeposits,
            @Schema(description = "Active deposit balances, one line per currency, the bank's currency first")
            List<CurrencyBalance> depositBalances,
            long todayTransactions
    ) {}

    @Schema(name = "DashboardCurrencyBalance")
    public record CurrencyBalance(String currencyCode, BigDecimal amount, long accounts) {}

    public record LoanPortfolioResponse(
            long totalLoans,
            double pctCurrent,
            double pct30to60,
            double pct60to90,
            double pct90plus,
            long countActive,
            long countInArrears,
            long countWrittenOff
    ) {}

    public record DepositAnalyticsResponse(
            long savingsCount,
            long checkingCount,
            long fixedDepositCount,
            long newThisMonth,
            @Schema(description = "Balances per currency, the bank's currency first")
            List<DepositBalances> balances
    ) {}

    @Schema(name = "DashboardDepositBalances")
    public record DepositBalances(
            String currencyCode,
            BigDecimal savings,
            BigDecimal checking,
            BigDecimal fixedDeposit,
            @Schema(description = "Average balance of the active accounts in this currency")
            BigDecimal average,
            long accounts
    ) {}

    public record RepaymentAnalyticsResponse(
            long installmentsDueThisMonth,
            long installmentsPaidThisMonth,
            long overdueInstallmentCount,
            @Schema(description = "Amounts and collection rate per currency, the bank's currency first")
            List<RepaymentAmounts> amounts
    ) {}

    @Schema(name = "DashboardRepaymentAmounts")
    public record RepaymentAmounts(
            String currencyCode,
            BigDecimal amountDue,
            BigDecimal amountCollected,
            @Schema(description = "Collected ÷ due in this currency, in percent (0 when nothing was due)")
            double collectionRate,
            BigDecimal overdueBalance
    ) {}
}
