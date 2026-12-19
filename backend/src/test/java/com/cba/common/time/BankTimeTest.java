package com.cba.common.time;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.TimeZone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("BankTime (Z.1)")
class BankTimeTest {

    static final ZoneId LAGOS = ZoneId.of("Africa/Lagos");
    private final TimeZone jvmDefault = TimeZone.getDefault();

    @AfterEach
    void restore() {
        TimeZone.setDefault(jvmDefault);
        BankTime.useSystemClock(LAGOS);
    }

    @Test
    @DisplayName("at 23:30 UTC on 19 December it is already 20 December in Lagos")
    void todayInTheBanksZone() {
        BankTime.useClock(Clock.fixed(Instant.parse("2026-12-19T23:30:00Z"), LAGOS));
        assertThat(BankTime.today()).isEqualTo(LocalDate.of(2026, 12, 20));
        assertThat(BankTime.now().getOffset().getTotalSeconds()).isEqualTo(3600);
    }

    @Test
    @DisplayName("a day starts at the bank's midnight: 1 December begins 30 November 23:00 UTC")
    void startOfDay() {
        assertThat(BankTime.startOf(LocalDate.of(2026, 12, 1))).isEqualTo(Instant.parse("2026-11-30T23:00:00Z"));
    }

    @Test
    @DisplayName("the setting becomes the bank's zone and the JVM default; an unknown zone refuses to start")
    void postProcessor() {
        var processor = new BankTimeZoneEnvironmentPostProcessor();
        processor.postProcessEnvironment(new MockEnvironment().withProperty(BankTime.PROPERTY, "Africa/Nairobi"), null);
        assertThat(BankTime.zone()).isEqualTo(ZoneId.of("Africa/Nairobi"));
        assertThat(TimeZone.getDefault().getID()).isEqualTo("Africa/Nairobi");

        processor.postProcessEnvironment(new MockEnvironment(), null);
        assertThat(BankTime.zone()).isEqualTo(LAGOS);

        assertThatThrownBy(() -> processor.postProcessEnvironment(
                new MockEnvironment().withProperty(BankTime.PROPERTY, "Lagos"), null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("BANK_TIME_ZONE");
    }
}
