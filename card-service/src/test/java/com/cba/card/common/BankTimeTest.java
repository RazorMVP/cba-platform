package com.cba.card.common;

import com.cba.card.terminal.Iso8583Builder;
import com.cba.card.wallet.PrepaidLimitProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.TimeZone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("BankTime (Z.2)")
class BankTimeTest {

    static final ZoneId LAGOS = ZoneId.of("Africa/Lagos");
    private final TimeZone jvmDefault = TimeZone.getDefault();

    @AfterEach
    void restore() {
        TimeZone.setDefault(jvmDefault);
        BankTime.useSystemClock(LAGOS);
    }

    @Test
    @DisplayName("at 23:30 UTC on 31 December it is already 1 January in Lagos — day and month")
    void todayAndMonthInTheBanksZone() {
        BankTime.useClock(Clock.fixed(Instant.parse("2026-12-31T23:30:00Z"), LAGOS));
        assertThat(BankTime.today()).isEqualTo(LocalDate.of(2027, 1, 1));
        assertThat(BankTime.month()).isEqualTo(YearMonth.of(2027, 1));
    }

    @Test
    @DisplayName("DE7 is GMT, DE12/DE13 are the bank's local time and date")
    void isoTimeFields() {
        BankTime.useClock(Clock.fixed(Instant.parse("2026-12-19T23:30:15Z"), LAGOS));
        assertThat(Iso8583Builder.transmissionDateTime()).isEqualTo("1219233015");
        assertThat(Iso8583Builder.localTime()).isEqualTo("003015");
        assertThat(Iso8583Builder.localDate()).isEqualTo("1220");
    }

    @Test
    @DisplayName("a day starts at the bank's midnight: 1 December begins 30 November 23:00 UTC")
    void startOfDay() {
        assertThat(BankTime.startOf(LocalDate.of(2026, 12, 1))).isEqualTo(Instant.parse("2026-11-30T23:00:00Z"));
    }

    @Test
    @DisplayName("the prepaid daily-load day is the bank's zone unless limit-zone is set")
    void prepaidLimitZone() {
        PrepaidLimitProperties props = new PrepaidLimitProperties();
        BankTime.useSystemClock(ZoneId.of("Africa/Nairobi"));
        assertThat(props.zone()).isEqualTo(ZoneId.of("Africa/Nairobi"));
        props.setLimitZone("Africa/Accra");
        assertThat(props.zone()).isEqualTo(ZoneId.of("Africa/Accra"));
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
