package com.cba.product;

/**
 * When a term deposit's interest is paid out (deposit open items P1a): at maturity — every deposit before P — or on
 * each 1- or 3-month anniversary of the start date, to another account of the customer. A product lists the ones it
 * offers ({@link DepositProduct#getAllowedInterestPayouts()}); a deposit chooses one at opening.
 */
public enum InterestPayoutFrequency {
    AT_MATURITY(0),
    MONTHLY(1),
    QUARTERLY(3);

    private final int months;

    InterestPayoutFrequency(int months) {
        this.months = months;
    }

    /** Months between payouts; 0 for {@link #AT_MATURITY}. */
    public int months() {
        return months;
    }

    public boolean isPeriodic() {
        return months > 0;
    }
}
