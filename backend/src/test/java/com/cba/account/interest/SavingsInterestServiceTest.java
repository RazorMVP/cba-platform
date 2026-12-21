package com.cba.account.interest;

import com.cba.product.InterestPostingPeriodType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static com.cba.product.InterestPostingPeriodType.ANNUAL;
import static com.cba.product.InterestPostingPeriodType.BIANNUAL;
import static com.cba.product.InterestPostingPeriodType.MONTHLY;
import static com.cba.product.InterestPostingPeriodType.QUARTERLY;
import static org.assertj.core.api.Assertions.assertThat;

/** Calendar posting periods (deposit open items W5a): savings interest is credited on the last day of each period. */
@DisplayName("SavingsInterestService — posting period ends")
class SavingsInterestServiceTest {

    @Test
    @DisplayName("monthly: every month's last day, leap February included; never mid-month")
    void monthly() {
        assertThat(end(MONTHLY, "2026-11-30")).isTrue();
        assertThat(end(MONTHLY, "2028-02-29")).isTrue();
        assertThat(end(MONTHLY, "2028-02-28")).isFalse();
        assertThat(end(MONTHLY, "2026-11-16")).isFalse();
    }

    @Test
    @DisplayName("quarterly, half-yearly, yearly: only the months that close the period")
    void longerPeriods() {
        assertThat(end(QUARTERLY, "2026-09-30")).isTrue();
        assertThat(end(QUARTERLY, "2026-11-30")).isFalse();
        assertThat(end(BIANNUAL, "2026-06-30")).isTrue();
        assertThat(end(BIANNUAL, "2026-09-30")).isFalse();
        assertThat(end(ANNUAL, "2026-12-31")).isTrue();
        assertThat(end(ANNUAL, "2026-06-30")).isFalse();
    }

    @Test
    @DisplayName("the next credit date is the first period end on or after the day")
    void nextPeriodEnd() {
        assertThat(SavingsInterestService.nextPeriodEnd(MONTHLY, LocalDate.parse("2026-12-21")))
                .isEqualTo("2026-12-31");
        assertThat(SavingsInterestService.nextPeriodEnd(QUARTERLY, LocalDate.parse("2026-10-01")))
                .isEqualTo("2026-12-31");
        assertThat(SavingsInterestService.nextPeriodEnd(BIANNUAL, LocalDate.parse("2026-06-30")))
                .as("today, when today ends the period").isEqualTo("2026-06-30");
        assertThat(SavingsInterestService.nextPeriodEnd(ANNUAL, LocalDate.parse("2027-01-01")))
                .isEqualTo("2027-12-31");
    }

    static boolean end(InterestPostingPeriodType period, String date) {
        return SavingsInterestService.isPeriodEnd(period, LocalDate.parse(date));
    }
}
