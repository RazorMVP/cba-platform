package com.cba.account.term;

import java.time.LocalDate;

/**
 * When a term deposit's periodic interest payouts fall (deposit open items P2a): on each 1- or 3-month anniversary of
 * the start date, counted from the start each time ({@code start.plusMonths(k × m)}), so a deposit started on the 31st
 * pays on the last day of shorter months and on the 31st again after them. A date on or after maturity is not a
 * payout: what is owed then is paid at maturity.
 */
public final class PayoutDates {

    private PayoutDates() {}

    /** The latest payout date on or before {@code date}, or null when none has come (or the deposit pays at maturity). */
    public static LocalDate lastDueOn(DepositAccountTerm term, LocalDate date) {
        if (!term.getInterestPayout().isPeriodic() || term.getStartDate() == null) return null;
        LocalDate last = null;
        for (int k = 1; ; k++) {
            LocalDate d = nth(term, k);
            if (d.isAfter(date) || !d.isBefore(term.getMaturityDate())) return last;
            last = d;
        }
    }

    /**
     * The payout date the nightly run settles on {@code date}: the latest one come since the last handled, or null.
     * A run that missed nights settles them together — the interest owed is the same.
     */
    public static LocalDate dueOn(DepositAccountTerm term, LocalDate date) {
        LocalDate last = lastDueOn(term, date);
        if (last == null) return null;
        LocalDate handled = term.getInterestPaidThrough();
        return handled == null || last.isAfter(handled) ? last : null;
    }

    /** The next payout date after the last one handled, or null when the rest is paid at maturity. */
    public static LocalDate next(DepositAccountTerm term) {
        if (!term.getInterestPayout().isPeriodic() || term.getStartDate() == null) return null;
        LocalDate after = term.getInterestPaidThrough() == null ? term.getStartDate() : term.getInterestPaidThrough();
        for (int k = 1; ; k++) {
            LocalDate d = nth(term, k);
            if (!d.isBefore(term.getMaturityDate())) return null;
            if (d.isAfter(after)) return d;
        }
    }

    private static LocalDate nth(DepositAccountTerm term, int k) {
        return term.getStartDate().plusMonths((long) k * term.getInterestPayout().months());
    }
}
