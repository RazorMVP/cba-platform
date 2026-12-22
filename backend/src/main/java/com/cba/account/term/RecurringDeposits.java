package com.cba.account.term;

import com.cba.common.exception.CbaException;
import com.cba.deposit.AccountApplicationRules;
import com.cba.product.LockInFrequencyType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A recurring deposit's instalments (GL posting PR 3e; plan docs/plans/2026-12-21-gl-pr3e-recurring-deposits.md).
 *
 * <p><b>Schedule (R2a):</b> an instalment of the amount fixed at opening falls due on the start date and then every
 * period (the product's frequency, copied to the term) while it is before maturity. Each date is counted from the
 * start, not from the previous one, so a monthly deposit started on 31 January falls due on 28/29 February and
 * 31 March.
 *
 * <p><b>Paid and missed (R3a) are derived, never stored:</b> the total paid in settles instalments in order, oldest
 * first, so a late payment clears the oldest missed instalment and an extra one pays ahead. An instalment is missed
 * when its due date has passed and it isn't fully paid. No penalty, no closure (PR 3 plan D6a).
 *
 * <p><b>Contributions (R4a):</b> each payment is recorded with its date; interest is earned on it from that day
 * ({@link TermDepositService#interestFor}). The term's principal is what has been paid in.
 */
@Component
@RequiredArgsConstructor
public class RecurringDeposits {

    private final TermDepositContributionRepository contributions;
    private final DepositAccountTermRepository termRepository;

    public enum InstalmentStatus { PAID, PARTLY_PAID, MISSED, DUE, UPCOMING }

    public record Instalment(int number, LocalDate dueDate, BigDecimal amount, BigDecimal paid, InstalmentStatus status) {}

    /**
     * Where a recurring deposit stands on {@code today}. {@code nextDueDate} is the first instalment not yet fully
     * paid that is due today or later (missed ones are counted in {@code instalmentsMissed} / {@code amountOverdue}).
     * Before activation the dates are projected from today.
     */
    public record Schedule(BigDecimal instalmentAmount, int recurringFrequency, LockInFrequencyType recurringFrequencyType,
                           int instalmentsTotal, int instalmentsPaid, int instalmentsMissed, BigDecimal amountOverdue,
                           LocalDate nextDueDate, BigDecimal totalPaidIn, BigDecimal remaining,
                           List<Instalment> instalments) {}

    /** What has been paid into the term so far. */
    public BigDecimal paidIn(DepositAccountTerm term) {
        return term.getId() == null ? BigDecimal.ZERO : contributions.sumAmountByTermId(term.getId());
    }

    public Schedule schedule(DepositAccountTerm term, LocalDate today) {
        LocalDate start = term.getStartDate() != null ? term.getStartDate() : today;
        LocalDate maturity = term.getMaturityDate() != null ? term.getMaturityDate()
                : AccountApplicationRules.endOf(start, term.getDepositPeriod(), term.getDepositPeriodType());
        return build(start, maturity, term.getRecurringFrequency(), term.getRecurringFrequencyType(),
                term.getInstalmentAmount(), paidIn(term), today);
    }

    /** {@code 400 EXCEEDS_SCHEDULE} unless {@code amount} fits in what the schedule still expects (R1a). */
    public void requireRoom(DepositAccountTerm term, BigDecimal amount) {
        LocalDate start = term.getStartDate();
        BigDecimal left = build(start, term.getMaturityDate(), term.getRecurringFrequency(), term.getRecurringFrequencyType(),
                term.getInstalmentAmount(), paidIn(term), start).remaining();
        if (amount.compareTo(left) > 0) {
            throw CbaException.badRequest("EXCEEDS_SCHEDULE",
                    "A recurring deposit takes its instalments and no more: " + left.stripTrailingZeros().toPlainString()
                            + " is left to pay under its schedule");
        }
    }

    /**
     * Records a payment that has just been credited to the deposit, in the same transaction: checks it fits the
     * schedule, stores it with its date, and makes the term's principal the total paid in.
     */
    public void record(DepositAccountTerm term, BigDecimal amount, LocalDate paidOn, UUID transactionId) {
        requireRoom(term, amount);
        BigDecimal before = paidIn(term);
        contributions.save(new TermDepositContribution(term.getId(), paidOn, amount, transactionId));
        term.setPrincipal(before.add(amount));
        termRepository.save(term);
    }

    /**
     * How many instalments a recurring deposit from {@code start} to {@code maturity} takes — the count its schedule
     * will have. A rate chart matches a recurring deposit's amount band on instalment × this (deposit open items R).
     */
    public static int instalmentCount(LocalDate start, LocalDate maturity, int frequency, LockInFrequencyType type) {
        return dueDates(start, maturity, frequency, type).size();
    }

    /** Due dates: start, then every period from the start while before maturity. */
    static List<LocalDate> dueDates(LocalDate start, LocalDate maturity, int frequency, LockInFrequencyType type) {
        List<LocalDate> dates = new ArrayList<>();
        for (int k = 0; ; k++) {
            LocalDate due = AccountApplicationRules.endOf(start, k * frequency, type);
            if (!due.isBefore(maturity)) return dates;
            dates.add(due);
        }
    }

    static Schedule build(LocalDate start, LocalDate maturity, int frequency, LockInFrequencyType type,
                          BigDecimal instalment, BigDecimal paidIn, LocalDate today) {
        List<LocalDate> dates = dueDates(start, maturity, frequency, type);
        List<Instalment> rows = new ArrayList<>(dates.size());
        BigDecimal left = paidIn;
        int paid = 0;
        int missed = 0;
        BigDecimal overdue = BigDecimal.ZERO;
        LocalDate next = null;
        for (int i = 0; i < dates.size(); i++) {
            LocalDate due = dates.get(i);
            BigDecimal settled = left.min(instalment).max(BigDecimal.ZERO);
            left = left.subtract(settled);
            InstalmentStatus status;
            if (settled.compareTo(instalment) >= 0) {
                status = InstalmentStatus.PAID;
                paid++;
            } else if (due.isBefore(today)) {
                status = InstalmentStatus.MISSED;
                missed++;
                overdue = overdue.add(instalment.subtract(settled));
            } else {
                status = due.isEqual(today) ? InstalmentStatus.DUE
                        : settled.signum() > 0 ? InstalmentStatus.PARTLY_PAID : InstalmentStatus.UPCOMING;
                if (next == null) next = due;
            }
            rows.add(new Instalment(i + 1, due, instalment, settled, status));
        }
        BigDecimal scheduled = instalment.multiply(BigDecimal.valueOf(dates.size()));
        return new Schedule(instalment, frequency, type, dates.size(), paid, missed, overdue, next, paidIn,
                scheduled.subtract(paidIn).max(BigDecimal.ZERO), rows);
    }
}
