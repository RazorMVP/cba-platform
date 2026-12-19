package com.cba.common.time;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.TimeZone;

/**
 * Reads the bank's time zone ({@code app.bank.time-zone}) once application.yml is loaded and before any bean
 * exists, refuses to start on an unknown zone, sets {@link BankTime} and makes it the JVM default zone (Z.1).
 *
 * <p>The JVM default matters where code can't be handed a clock: pgjdbc sends it as the session
 * {@code TimeZone} of every connection (so {@code CURRENT_DATE} in queries and report SQL is the bank's day),
 * Quartz and {@code @Scheduled} crons, and libraries. It must be set before the first connection, which is why
 * this is an environment post-processor (registered in {@code META-INF/spring.factories}) and not a bean.
 */
public class BankTimeZoneEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String configured = environment.getProperty(BankTime.PROPERTY, BankTime.DEFAULT_ZONE).trim();
        ZoneId zone;
        try {
            zone = ZoneId.of(configured);
        } catch (DateTimeException e) {
            throw new IllegalStateException(BankTime.PROPERTY + " (BANK_TIME_ZONE) '" + configured
                    + "' is not a time zone; use a region id such as Africa/Lagos", e);
        }
        TimeZone.setDefault(TimeZone.getTimeZone(zone));
        BankTime.configure(zone);
    }

    /** After the config data (application.yml, environment variables) is loaded. */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
