package com.cba.card.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.TimeZone;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Z.2: card-service's day. Tests run with {@code -Duser.timezone=UTC}, like the production containers.
 */
@DisplayName("Z.2 — card-service's day")
class BankDayIntegrationTest extends AbstractCardIntegrationTest {

    @Autowired JdbcTemplate jdbc;

    @Test
    @DisplayName("before Z.2: the JVM and the database session run on the server's zone (UTC)")
    void serverZone() {
        assertThat(TimeZone.getDefault().getID()).isEqualTo("UTC");
        assertThat(jdbc.queryForObject("SELECT current_setting('TimeZone')", String.class)).isEqualTo("UTC");
    }
}
