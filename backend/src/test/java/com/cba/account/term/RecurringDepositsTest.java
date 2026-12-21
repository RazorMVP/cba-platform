package com.cba.account.term;

import com.cba.product.LockInFrequencyType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The schedule maths of a recurring deposit (PR 3e, R2a / R3a). */
@DisplayName("Recurring deposit schedule")
class RecurringDepositsTest {

    static final BigDecimal HUNDRED = new BigDecimal("100");

    @Test
    @DisplayName("each due date is counted from the start, so month ends stay month ends")
    void monthEnds() {
        List<LocalDate> dates = RecurringDeposits.dueDates(LocalDate.of(2026, 1, 31), LocalDate.of(2026, 7, 31),
                1, LockInFrequencyType.MONTHS);
        assertThat(dates).containsExactly(LocalDate.of(2026, 1, 31), LocalDate.of(2026, 2, 28), LocalDate.of(2026, 3, 31),
                LocalDate.of(2026, 4, 30), LocalDate.of(2026, 5, 31), LocalDate.of(2026, 6, 30));
        assertThat(RecurringDeposits.dueDates(LocalDate.of(2028, 1, 31), LocalDate.of(2028, 3, 1), 1,
                LockInFrequencyType.MONTHS)).as("leap year").contains(LocalDate.of(2028, 2, 29));
    }

    @Test
    @DisplayName("nothing falls due on the maturity date; weekly and every-n frequencies")
    void frequencies() {
        assertThat(RecurringDeposits.dueDates(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1), 1,
                LockInFrequencyType.WEEKS)).hasSize(5);
        assertThat(RecurringDeposits.dueDates(LocalDate.of(2026, 1, 1), LocalDate.of(2027, 1, 1), 3,
                LockInFrequencyType.MONTHS)).containsExactly(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 4, 1),
                LocalDate.of(2026, 7, 1), LocalDate.of(2026, 10, 1));
    }

    @Test
    @DisplayName("the total paid in settles instalments oldest first; missed = due date passed and not fully paid")
    void statuses() {
        LocalDate start = LocalDate.of(2026, 1, 1);
        // Paid 250 of six monthly 100s; today is 1 Apr: Jan, Feb paid; Mar half paid and missed; Apr due today.
        RecurringDeposits.Schedule s = RecurringDeposits.build(start, LocalDate.of(2026, 7, 1), 1,
                LockInFrequencyType.MONTHS, HUNDRED, new BigDecimal("250"), LocalDate.of(2026, 4, 1));
        assertThat(s.instalments()).extracting(RecurringDeposits.Instalment::status).containsExactly(
                RecurringDeposits.InstalmentStatus.PAID, RecurringDeposits.InstalmentStatus.PAID,
                RecurringDeposits.InstalmentStatus.MISSED, RecurringDeposits.InstalmentStatus.DUE,
                RecurringDeposits.InstalmentStatus.UPCOMING, RecurringDeposits.InstalmentStatus.UPCOMING);
        assertThat(s.instalments().get(2).paid()).isEqualByComparingTo("50");
        assertThat(s.instalmentsPaid()).isEqualTo(2);
        assertThat(s.instalmentsMissed()).isEqualTo(1);
        assertThat(s.amountOverdue()).isEqualByComparingTo("50");
        assertThat(s.nextDueDate()).isEqualTo(LocalDate.of(2026, 4, 1));
        assertThat(s.remaining()).isEqualByComparingTo("350");
    }

    @Test
    @DisplayName("money paid ahead settles future instalments; a part payment ahead is PARTLY_PAID")
    void paidAhead() {
        RecurringDeposits.Schedule s = RecurringDeposits.build(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 4, 1), 1,
                LockInFrequencyType.MONTHS, HUNDRED, new BigDecimal("230"), LocalDate.of(2026, 1, 10));
        assertThat(s.instalments()).extracting(RecurringDeposits.Instalment::status).containsExactly(
                RecurringDeposits.InstalmentStatus.PAID, RecurringDeposits.InstalmentStatus.PAID,
                RecurringDeposits.InstalmentStatus.PARTLY_PAID);
        assertThat(s.nextDueDate()).isEqualTo(LocalDate.of(2026, 3, 1));
        assertThat(s.instalmentsMissed()).isZero();
        assertThat(s.remaining()).isEqualByComparingTo("70");
    }
}
