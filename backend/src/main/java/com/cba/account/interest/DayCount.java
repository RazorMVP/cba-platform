package com.cba.account.interest;

import com.cba.product.DaysInYearType;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * Simple interest on a deposit between two dates, on the product's day-count basis — shared by term deposits (3a) and
 * savings accounts (deposit open items W1a).
 */
public final class DayCount {

    private DayCount() {}

    /**
     * {@code amount × ratePercent / 100 × days / days in the year}, unrounded (scale 12): the caller rounds once, so a
     * sum of many periods never drifts. {@code ACTUAL} (and null) counts each night in the calendar year it starts in,
     * at that year's length, so a leap year's nights earn 1/366; the fixed bases divide by 360, 364 or 365.
     */
    public static BigDecimal interest(BigDecimal amount, BigDecimal ratePercent, LocalDate from, LocalDate through,
                                      DaysInYearType basis) {
        BigDecimal perYear = amount.multiply(ratePercent)
                .divide(BigDecimal.valueOf(100), 12, RoundingMode.HALF_UP);
        LocalDate cursor = from;
        BigDecimal total = BigDecimal.ZERO;
        if (basis == null || basis == DaysInYearType.ACTUAL) {
            while (cursor.isBefore(through)) {
                LocalDate nextYear = LocalDate.of(cursor.getYear() + 1, 1, 1);
                LocalDate segmentEnd = through.isBefore(nextYear) ? through : nextYear;
                total = total.add(perYear.multiply(BigDecimal.valueOf(ChronoUnit.DAYS.between(cursor, segmentEnd)))
                        .divide(BigDecimal.valueOf(cursor.lengthOfYear()), 12, RoundingMode.HALF_UP));
                cursor = segmentEnd;
            }
            return total;
        }
        int year = switch (basis) {
            case DAYS_360 -> 360;
            case DAYS_364 -> 364;
            default -> 365;
        };
        return perYear.multiply(BigDecimal.valueOf(ChronoUnit.DAYS.between(cursor, through)))
                .divide(BigDecimal.valueOf(year), 12, RoundingMode.HALF_UP);
    }
}
