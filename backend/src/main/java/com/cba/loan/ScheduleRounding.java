package com.cba.loan;

import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import com.cba.common.time.BankTime;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * L.1: keeps every amount a borrower is asked to pay on a loan a whole minor unit of its currency. Schedules built
 * before L.1 hold instalments to 4 decimal places, and an interest waiver can leave a fraction too; neither can be
 * settled by a cash or account payment, so a borrower who paid in full stayed "partly paid" and counted days past due.
 *
 * <p>The loan's unsettled instalments are taken in due-date order. First, a sub-unit part of an instalment's unpaid
 * principal (left by a whole-kobo payment against 4-dp interest, which is paid first) moves to the last instalment —
 * the loan's principal is unchanged, so it still equals the outstanding balance and the portfolio account (L3a), and an
 * instalment paid "in full" in whole kobo settles. Then the <em>cumulative</em> unpaid total is rounded HALF_EVEN;
 * each instalment's new unpaid total is the difference between consecutive rounded totals, so the loan moves by at
 * most half a minor unit, and the difference goes to the instalment's interest. Where an instalment has no unpaid
 * interest to lower, it is rounded up instead. Interest already accrued above the new figure is taken back
 * ({@link LoanGlPosting#postAccrualCorrection}, IFRS 9 B5.4.6); a rise is accrued by the next accrual run (L4a). A
 * written-off loan's schedule is its legal debt and is re-rounded with no journal: its balances are off the books.
 */
@Service
@Slf4j
public class ScheduleRounding {

    static final List<LoanStatus> RUNNING = List.of(LoanStatus.ACTIVE, LoanStatus.IN_ARREARS, LoanStatus.WRITTEN_OFF);
    private static final String LOCK = "SELECT pg_try_advisory_lock(hashtext('loan-schedule-rounding'))";
    private static final String UNLOCK = "SELECT pg_advisory_unlock(hashtext('loan-schedule-rounding'))";

    private final LoanRepository loanRepository;
    private final LoanGlPosting loanGlPosting;
    private final AuditLogService auditLogService;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate perLoan;
    private final TransactionTemplate readOnly;

    public ScheduleRounding(LoanRepository loanRepository, LoanGlPosting loanGlPosting, AuditLogService auditLogService,
                            JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.loanRepository = loanRepository;
        this.loanGlPosting = loanGlPosting;
        this.auditLogService = auditLogService;
        this.jdbc = jdbc;
        this.perLoan = new TransactionTemplate(transactionManager);
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
    }

    /** One instalment's change: principal moved to (+) or from (−) it, and its interest change. */
    record Change(LoanRepaymentSchedule instalment, BigDecimal principalShift, BigDecimal delta) { }

    /** What re-rounding a loan did (or, on a dry run, would do). */
    public record Result(String currencyCode, BigDecimal delta, int instalmentsChanged, BigDecimal accrualCorrection) {
        boolean changed() {
            return instalmentsChanged > 0;
        }
    }

    /** Totals per currency — amounts in different currencies are never added. */
    public record CurrencyTotal(String currencyCode, int loans, int instalments, BigDecimal interestChange,
                                BigDecimal accrualCorrection) { }

    public record Report(boolean dryRun, LocalDate date, int loansChecked, int loansChanged, List<CurrencyTotal> totals,
                         List<UUID> failed) { }

    /**
     * Re-rounds every running loan (ACTIVE, IN_ARREARS, WRITTEN_OFF), one transaction per loan, the loan row locked.
     * {@code dryRun} computes the same changes and writes nothing. One run at a time across pods (a session advisory
     * lock): {@code 409 ROUNDING_RUNNING}. A loan already whole changes nothing, so a second run is a no-op.
     */
    public Report run(boolean dryRun) {
        Report report = jdbc.execute((ConnectionCallback<Report>) con -> {
            try (PreparedStatement ps = con.prepareStatement(LOCK); ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || !rs.getBoolean(1)) return null;
            }
            try {
                return runLocked(dryRun);
            } finally {
                try (PreparedStatement ps = con.prepareStatement(UNLOCK)) {
                    ps.execute();
                }
            }
        });
        if (report == null) {
            throw CbaException.conflict("ROUNDING_RUNNING", "Loan schedules are already being re-rounded");
        }
        return report;
    }

    private Report runLocked(boolean dryRun) {
        LocalDate today = BankTime.today();
        List<UUID> ids = readOnly.execute(s -> loanRepository.findIdsByStatusIn(RUNNING));
        Map<String, BigDecimal[]> sums = new TreeMap<>();
        Map<String, int[]> counts = new TreeMap<>();
        List<UUID> failed = new ArrayList<>();
        int changed = 0;
        for (UUID id : ids == null ? List.<UUID>of() : ids) {
            Result r;
            try {
                r = dryRun
                        ? readOnly.execute(s -> preview(loanRepository.findById(id).orElseThrow()))
                        : perLoan.execute(s -> reround(loanRepository.findByIdForUpdate(id).orElseThrow(), today));
            } catch (RuntimeException e) {
                // One loan that can't be re-rounded (its product's currency unreadable, a closed period) doesn't stop
                // the rest; it is listed and the run can be repeated once it is fixed.
                log.warn("Schedule rounding: loan {} skipped: {}", id, e.getClass().getSimpleName());
                failed.add(id);
                continue;
            }
            if (r == null || !r.changed()) continue;
            changed++;
            BigDecimal[] s = sums.computeIfAbsent(r.currencyCode(), k -> new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO});
            s[0] = s[0].add(r.delta());
            s[1] = s[1].add(r.accrualCorrection());
            int[] c = counts.computeIfAbsent(r.currencyCode(), k -> new int[2]);
            c[0]++;
            c[1] += r.instalmentsChanged();
        }
        List<CurrencyTotal> totals = sums.entrySet().stream().map(e -> new CurrencyTotal(e.getKey(),
                counts.get(e.getKey())[0], counts.get(e.getKey())[1], e.getValue()[0], e.getValue()[1])).toList();
        int checked = ids == null ? 0 : ids.size();
        log.info("Schedule rounding{}: {} loans checked, {} changed, {} failed", dryRun ? " (dry run)" : "", checked,
                changed, failed.size());
        return new Report(dryRun, today, checked, changed, totals, failed);
    }

    /** What {@link #reround} would change, writing nothing. */
    public Result preview(Loan loan) {
        List<Change> changes = changes(loan);
        BigDecimal correction = BigDecimal.ZERO;
        if (loan.getStatus() != LoanStatus.WRITTEN_OFF) {
            for (Change c : changes) {
                BigDecimal excess = c.instalment().getInterestAccrued()
                        .subtract(c.instalment().getInterestDue().add(c.delta()));
                if (excess.signum() > 0) correction = correction.add(excess);
            }
        }
        return new Result(currency(loan), sum(changes), changes.size(), correction);
    }

    /**
     * Makes the loan's unpaid amounts whole minor units, in the caller's transaction: changes each instalment's
     * interest, takes back interest accrued above it (one journal), and audits {@code LOAN SCHEDULE_ROUNDED}.
     * Nothing happens to a loan already whole.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Result reround(Loan loan, LocalDate date) {
        List<Change> changes = changes(loan);
        if (changes.isEmpty()) return new Result(currency(loan), BigDecimal.ZERO, 0, BigDecimal.ZERO);
        boolean booked = loan.getStatus() != LoanStatus.WRITTEN_OFF;
        BigDecimal correction = BigDecimal.ZERO;
        for (Change c : changes) {
            LoanRepaymentSchedule i = c.instalment();
            i.setPrincipalDue(i.getPrincipalDue().add(c.principalShift()));
            i.setInterestDue(i.getInterestDue().add(c.delta()));
            BigDecimal excess = i.getInterestAccrued().subtract(i.getInterestDue());
            if (booked && excess.signum() > 0) {
                i.setInterestAccrued(i.getInterestDue());
                correction = correction.add(excess);
            }
            i.refreshStatus(date);
        }
        if (correction.signum() > 0) {
            loanGlPosting.postAccrualCorrection(loan, correction, loan.isNonPerforming(), date);
            if (loan.isNonPerforming()) {
                loan.setInterestInSuspense(loan.getInterestInSuspense().subtract(correction).max(BigDecimal.ZERO));
            }
        }
        loanRepository.save(loan);
        BigDecimal delta = sum(changes);
        auditLogService.log("LOAN", loan.getId().toString(), "SCHEDULE_ROUNDED", null, AuditValues.of(
                "currencyCode", currency(loan), "interestChange", delta, "instalmentsChanged", changes.size(),
                "accrualCorrection", correction));
        return new Result(currency(loan), delta, changes.size(), correction);
    }

    /** What each unsettled instalment needs for its unpaid total to be a whole minor unit (L3a). */
    static List<Change> changes(Loan loan) {
        int digits = RepaymentScheduleEngine.minorDigits(currency(loan));
        List<LoanRepaymentSchedule> open = loan.getRepaymentSchedule().stream()
                .filter(i -> !i.isSettled())
                .sorted(Comparator.comparingInt(LoanRepaymentSchedule::getInstallmentNo))
                .toList();
        if (open.isEmpty()) return List.of();

        // 1. Sub-unit principal moves to the last instalment; the loan's principal is unchanged.
        Map<LoanRepaymentSchedule, BigDecimal> shift = new java.util.IdentityHashMap<>();
        LoanRepaymentSchedule last = open.get(open.size() - 1);
        for (LoanRepaymentSchedule i : open) {
            if (i == last) continue;
            BigDecimal unpaid = i.unpaidPrincipal();
            BigDecimal fraction = unpaid.subtract(unpaid.setScale(digits, RoundingMode.FLOOR));
            if (fraction.signum() > 0) {
                shift.merge(i, fraction.negate(), BigDecimal::add);
                shift.merge(last, fraction, BigDecimal::add);
            }
        }

        // 2. The cumulative unpaid total rounded; each instalment's difference goes to its interest.
        List<Change> changes = new ArrayList<>();
        BigDecimal cumulative = BigDecimal.ZERO;
        BigDecimal roundedSoFar = BigDecimal.ZERO;
        for (LoanRepaymentSchedule i : open) {
            BigDecimal moved = shift.getOrDefault(i, BigDecimal.ZERO);
            BigDecimal unpaid = i.unpaid().add(moved);
            cumulative = cumulative.add(unpaid);
            BigDecimal rounded = cumulative.setScale(digits, RepaymentScheduleEngine.ROUNDING);
            BigDecimal target = rounded.subtract(roundedSoFar);
            BigDecimal delta = target.subtract(unpaid);
            if (delta.signum() < 0 && delta.negate().compareTo(i.unpaidInterest()) > 0) {
                // No unpaid interest to lower by that much: round this instalment up instead.
                target = unpaid.setScale(digits, RoundingMode.CEILING);
                delta = target.subtract(unpaid);
                rounded = roundedSoFar.add(target);
            }
            roundedSoFar = rounded;
            if (delta.signum() != 0 || moved.signum() != 0) changes.add(new Change(i, moved, delta));
        }
        return changes;
    }

    private static BigDecimal sum(List<Change> changes) {
        return changes.stream().map(Change::delta).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static String currency(Loan loan) {
        return loan.getProduct().getCurrencyCode();
    }
}
