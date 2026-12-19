package com.cba.card.common;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * The bank's day in card-service (Z.2 — the backend's twin is {@code com.cba.common.time.BankTime}). Every
 * business date — the settlement batch date, scheme report and reconciliation dates, dispute and chargeback
 * deadlines, bureau dates, the rate/fee effective date, the card-expiry month — comes from here, in the bank's
 * time zone ({@code app.bank.time-zone}, env {@code BANK_TIME_ZONE}, default {@code Africa/Lagos}).
 *
 * <p>Never {@code LocalDate.now()}, {@code LocalDateTime.now()} or {@code YearMonth.now()}: they read the JVM's
 * zone, which is UTC in the containers, so between 00:00 and 01:00 Lagos a purchase went into yesterday's
 * batch ({@code NoSystemClockGuardTest} fails on one in {@code src/main}). A static facade, not a bean, so
 * plain helpers ({@code Iso8583Builder}) can use it too.
 *
 * <p>{@link BankTimeZoneEnvironmentPostProcessor} sets the zone at startup, before any connection or scheduler
 * exists, and sets the JVM default zone to the same, so SQL date casts (pgjdbc sends the JVM zone as the session
 * {@code TimeZone}) and {@code @Scheduled} follow the bank's day too.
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

    /** This month in the bank's time zone — card expiry (YYMM) is a month. */
    public static YearMonth month() {
        return YearMonth.now(clock);
    }

    /** The bank's wall-clock time — DE12/DE13 (local transaction time/date) and the RRN's day and hour. */
    public static LocalDateTime localNow() {
        return LocalDateTime.now(clock);
    }

    /** The time in UTC — DE7, transmission date and time, is GMT in ISO 8583, whatever the bank's zone. */
    public static LocalDateTime utcNow() {
        return LocalDateTime.now(clock.withZone(ZoneOffset.UTC));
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
