package com.cba.integration;

import com.cba.account.AccountHoldRepository;
import com.cba.account.AccountService;
import com.cba.cob.CobJobDefinition;
import com.cba.common.time.BankTime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.quartz.CronTrigger;
import org.quartz.Scheduler;
import org.quartz.TriggerKey;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.TimeZone;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Z.1: the bank's day. Tests run with {@code -Duser.timezone=UTC}, like the production containers, and the
 * bank's zone is {@code Africa/Lagos} (UTC+1): before Z.1 every "today" between 00:00 and 01:00 Lagos was
 * yesterday's, the nightly CoB fired at 00:55 Lagos, and SQL {@code CURRENT_DATE} was UTC's day.
 */
@DisplayName("Z.1 — the bank's day")
class BankDayIT extends AbstractIntegrationTest {

    static final ZoneId LAGOS = ZoneId.of("Africa/Lagos");
    static final UUID KES_CHECKING_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000005");

    @Autowired JdbcTemplate jdbc;
    @Autowired Scheduler scheduler;
    @Autowired AccountHoldRepository holds;
    @Autowired AccountService accountService;

    @AfterEach
    void systemClock() {
        BankTime.useSystemClock(LAGOS);
    }

    @Test
    @DisplayName("the JVM, the database session and the nightly CoB trigger are on the bank's zone, not the server's UTC")
    void bankZone() throws Exception {
        assertThat(BankTime.zone()).isEqualTo(LAGOS);
        assertThat(TimeZone.getDefault().getID()).isEqualTo("Africa/Lagos");
        assertThat(jdbc.queryForObject("SELECT current_setting('TimeZone')", String.class)).isEqualTo("Africa/Lagos");
        assertThat(jdbc.queryForObject("SELECT CURRENT_DATE", LocalDate.class)).isEqualTo(BankTime.today());

        CronTrigger cob = (CronTrigger) scheduler.getTrigger(
                TriggerKey.triggerKey(CobJobDefinition.TRIGGER_NAME, CobJobDefinition.TRIGGER_GROUP));
        assertThat(cob.getCronExpression()).isEqualTo("0 55 23 * * ?");
        assertThat(cob.getTimeZone().getID()).isEqualTo("Africa/Lagos");
    }

    @Test
    @DisplayName("at 00:30 Lagos a hold expiring today still holds; yesterday's doesn't (it was UTC's CURRENT_DATE)")
    void holdAtHalfPastMidnight() {
        UUID account = account();
        hold(account, "100.00", "2026-12-20");
        hold(account, "50.00", "2026-12-19");

        // 2026-12-19 23:30 UTC = 2026-12-20 00:30 Lagos
        BankTime.useClock(Clock.fixed(Instant.parse("2026-12-19T23:30:00Z"), LAGOS));
        assertThat(BankTime.today()).isEqualTo(LocalDate.parse("2026-12-20"));
        assertThat(holds.sumActiveHoldsByAccount(account)).isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("a statement for 1 December starts at Lagos midnight, not 01:00 Lagos")
    void statementDay() {
        UUID account = account();
        UUID earlyFirst = transaction(account, "2026-11-30T23:30:00Z");   // 1 Dec 00:30 Lagos
        UUID earlySecond = transaction(account, "2026-12-01T23:30:00Z");  // 2 Dec 00:30 Lagos

        var page = accountService.getTransactionsByDateRange(account, LocalDate.parse("2026-12-01"),
                LocalDate.parse("2026-12-01"), PageRequest.of(0, 20));
        assertThat(page.getContent()).extracting(t -> t.id()).containsExactly(earlyFirst);
        assertThat(page.getContent()).extracting(t -> t.id()).doesNotContain(earlySecond);
    }

    private UUID account() {
        UUID customer = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted,
                                       email_encrypted, date_of_birth, kyc_status, created_by)
                VALUES (?, ?, 'DEMO_ENC:Bank', 'DEMO_ENC:Day', 'DEMO_ENC:z1@example.com', DATE '1990-01-01', 'ACTIVE', 'z1-it')""",
                customer, "Z1-" + customer.toString().substring(0, 8));
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'CHECKING', 'ACTIVE', 1000.00, 'KES', DATE '2025-01-01', 'z1-it')""",
                id, "Z1-" + id.toString().substring(0, 8), customer, KES_CHECKING_PRODUCT);
        return id;
    }

    private void hold(UUID account, String amount, String expiry) {
        jdbc.update("INSERT INTO account_holds (account_id, amount, reason, status, expiry_date) "
                + "VALUES (?, ?::numeric, 'z1-it', 'ACTIVE', ?::date)", account, amount, expiry);
    }

    private UUID transaction(UUID account, String at) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO transactions (id, account_id, transaction_type, amount, running_balance, currency_code,
                                          reference_number, transaction_date, value_date, created_by)
                VALUES (?, ?, 'DEPOSIT', 10.00, 1010.00, 'KES', ?, ?, ?::date, 'z1-it')""",
                id, account, "Z1-" + id.toString().substring(0, 8), Timestamp.from(Instant.parse(at)),
                Instant.parse(at).atZone(LAGOS).toLocalDate().toString());
        return id;
    }
}
