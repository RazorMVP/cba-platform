package com.cba.account.term;

import com.cba.product.InterestPayoutFrequency;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("PayoutDates — when a term deposit's periodic interest payouts fall (deposit open items P2a)")
class PayoutDatesTest {

    static DepositAccountTerm term(InterestPayoutFrequency payout, LocalDate start, LocalDate maturity) {
        DepositAccountTerm t = new DepositAccountTerm();
        t.setInterestPayout(payout);
        t.setStartDate(start);
        t.setMaturityDate(maturity);
        return t;
    }

    @Test
    @DisplayName("counted from the start each time: a deposit started on 31 January pays on 28 February, then 31 March")
    void endOfMonthStart() {
        DepositAccountTerm t = term(InterestPayoutFrequency.MONTHLY, LocalDate.of(2026, 1, 31), LocalDate.of(2027, 1, 31));
        assertThat(PayoutDates.lastDueOn(t, LocalDate.of(2026, 2, 27))).isNull();
        assertThat(PayoutDates.lastDueOn(t, LocalDate.of(2026, 2, 28))).isEqualTo(LocalDate.of(2026, 2, 28));
        assertThat(PayoutDates.lastDueOn(t, LocalDate.of(2026, 3, 31))).isEqualTo(LocalDate.of(2026, 3, 31));
        t.setInterestPaidThrough(LocalDate.of(2026, 2, 28));
        assertThat(PayoutDates.next(t)).isEqualTo(LocalDate.of(2026, 3, 31));
    }

    @Test
    @DisplayName("quarterly: every 3 months; a run that missed payouts settles the latest one")
    void quarterlyAndMissedRuns() {
        DepositAccountTerm t = term(InterestPayoutFrequency.QUARTERLY, LocalDate.of(2026, 6, 21), LocalDate.of(2027, 6, 21));
        assertThat(PayoutDates.next(t)).isEqualTo(LocalDate.of(2026, 9, 21));
        assertThat(PayoutDates.dueOn(t, LocalDate.of(2026, 9, 20))).isNull();
        assertThat(PayoutDates.dueOn(t, LocalDate.of(2026, 12, 22))).isEqualTo(LocalDate.of(2026, 12, 21));
        t.setInterestPaidThrough(LocalDate.of(2026, 12, 21));
        assertThat(PayoutDates.dueOn(t, LocalDate.of(2026, 12, 22))).as("handled").isNull();
        assertThat(PayoutDates.next(t)).isEqualTo(LocalDate.of(2027, 3, 21));
    }

    @Test
    @DisplayName("the anniversary that is the maturity date is not a payout: maturity pays the rest")
    void maturityIsNotAPayout() {
        DepositAccountTerm t = term(InterestPayoutFrequency.QUARTERLY, LocalDate.of(2026, 6, 21), LocalDate.of(2027, 6, 21));
        t.setInterestPaidThrough(LocalDate.of(2027, 3, 21));
        assertThat(PayoutDates.next(t)).isNull();
        assertThat(PayoutDates.dueOn(t, LocalDate.of(2027, 6, 21))).isNull();
    }

    @Test
    @DisplayName("at maturity, or not started: no payout dates")
    void none() {
        assertThat(PayoutDates.next(term(InterestPayoutFrequency.AT_MATURITY, LocalDate.of(2026, 6, 21),
                LocalDate.of(2027, 6, 21)))).isNull();
        assertThat(PayoutDates.dueOn(term(InterestPayoutFrequency.MONTHLY, null, null), LocalDate.of(2026, 6, 21))).isNull();
    }
}
