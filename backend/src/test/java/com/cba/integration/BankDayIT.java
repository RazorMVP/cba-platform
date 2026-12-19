package com.cba.integration;

import com.cba.cob.CobJobDefinition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.quartz.CronTrigger;
import org.quartz.Scheduler;
import org.quartz.TriggerKey;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Z.1: the bank's day. Tests run with {@code -Duser.timezone=UTC}, like the production containers.
 */
@DisplayName("Z.1 — the bank's day")
class BankDayIT extends AbstractIntegrationTest {

    @Autowired JdbcTemplate jdbc;
    @Autowired Scheduler scheduler;

    @Test
    @DisplayName("before Z.1: the database session and the nightly CoB trigger run on the server's zone (UTC)")
    void serverZone() throws Exception {
        assertThat(jdbc.queryForObject("SELECT current_setting('TimeZone')", String.class)).isEqualTo("UTC");
        CronTrigger cob = (CronTrigger) scheduler.getTrigger(
                TriggerKey.triggerKey(CobJobDefinition.TRIGGER_NAME, CobJobDefinition.TRIGGER_GROUP));
        assertThat(cob.getCronExpression()).isEqualTo("0 55 23 * * ?");
        assertThat(cob.getTimeZone().getID()).isEqualTo("UTC");
    }
}
