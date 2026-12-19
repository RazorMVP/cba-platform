package com.cba.common.time;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;

/**
 * The bank's day (Z.1). Every business date — "today" for an opening, a value date, a due date, the
 * dashboard's windows, the CoB business date — comes from here, in the bank's time zone
 * ({@code app.bank.time-zone}, env {@code BANK_TIME_ZONE}, default {@code Africa/Lagos}).
 *
 * <p>Never {@code LocalDate.now()}: it reads the JVM's zone, which is UTC in the containers, so between
 * 00:00 and 01:00 Lagos every date was yesterday's ({@code NoSystemClockGuardTest} fails on one in
 * {@code src/main}). A static facade, not a bean, because entity initialisers need it too
 * ({@code Account.openedDate}, {@code Transaction.valueDate}).
 *
 * <p>{@link BankTimeZoneEnvironmentPostProcessor} sets the zone at startup, before any connection or
 * scheduler exists, and sets the JVM default zone to the same, so SQL {@code CURRENT_DATE} (pgjdbc sends the
 * JVM zone as the session {@code TimeZone}), Quartz and {@code @Scheduled} follow the bank's day too.
 */
public final class BankTime {

    public static final String PROPERTY = "app.bank.time-zone";
    public static final String DEFAULT_ZONE = "Africa/Lagos";

    private static volatile ZoneId zone = ZoneId.of(DEFAULT_ZONE);
    private static volatile Clock clock = Clock.system(zone);

    private BankTime() {}

    /** Today in the bank's time zone. */
    public static LocalDate today() {
        return LocalDate.now(clock);
    }

    /** Now, with the bank's offset. */
    public static OffsetDateTime now() {
        return OffsetDateTime.now(clock);
    }

    public static ZoneId zone() {
        return zone;
    }

    /** The first instant of {@code date} in the bank's time zone — where a date filter's day begins. */
    public static Instant startOf(LocalDate date) {
        return date.atStartOfDay(zone).toInstant();
    }

    /** Set once at startup by {@link BankTimeZoneEnvironmentPostProcessor}. */
    static void configure(ZoneId bankZone) {
        zone = bankZone;
        clock = Clock.system(bankZone);
    }

    /** Tests only: read the time from {@code fixed} (its zone becomes the bank's). Undo with {@link #useSystemClock()}. */
    public static void useClock(Clock fixed) {
        clock = fixed;
        zone = fixed.getZone();
    }

    /** Tests only: back to the system clock in {@code zone}. */
    public static void useSystemClock(ZoneId bankZone) {
        configure(bankZone);
    }

    /** Tests only: back to the system clock in the configured zone. */
    public static void useSystemClock() {
        configure(zone);
    }
}
