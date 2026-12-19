package com.cba.card.integration;

import com.cba.card.common.BankTime;
import com.cba.card.settlement.SettlementBatch;
import com.cba.card.settlement.SettlementService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.TimeZone;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Z.2: card-service's day is the bank's. Tests run with {@code -Duser.timezone=UTC}, like the production
 * containers, so these pass only because card-service sets the bank's zone itself.
 */
@DisplayName("Z.2 — card-service's day")
class BankDayIntegrationTest extends AbstractCardIntegrationTest {

    static final ZoneId LAGOS = ZoneId.of("Africa/Lagos");
    /** Far ahead of any real date, so no other test's "today" batch is touched; removed afterwards. */
    static final LocalDate FUTURE_DAY = LocalDate.of(2031, 6, 15);

    @Autowired JdbcTemplate jdbc;
    @Autowired SettlementService settlementService;

    @AfterEach
    void restore() {
        BankTime.useSystemClock(LAGOS);
        jdbc.update("DELETE FROM settlement_batches WHERE settlement_date = ?", FUTURE_DAY);
    }

    @Test
    @DisplayName("the JVM and the database session run on the bank's zone, not the server's")
    void bankZone() {
        assertThat(TimeZone.getDefault().getID()).isEqualTo("Africa/Lagos");
        assertThat(jdbc.queryForObject("SELECT current_setting('TimeZone')", String.class)).isEqualTo("Africa/Lagos");
        assertThat(BankTime.zone()).isEqualTo(LAGOS);
    }

    @Test
    @DisplayName("an approval at 00:30 Lagos goes into that Lagos day's settlement batch, not the UTC day's")
    void batchDateIsTheBanksDay() {
        BankTime.useClock(Clock.fixed(Instant.parse("2031-06-14T23:30:00Z"), LAGOS));   // 00:30 on 15 June, Lagos
        SettlementBatch batch = settlementService.openOrGetTodaysBatch();
        assertThat(batch.getSettlementDate()).isEqualTo(FUTURE_DAY);
    }
}
