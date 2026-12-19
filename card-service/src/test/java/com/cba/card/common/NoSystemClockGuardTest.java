package com.cba.card.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Z.2 guard: business dates come from {@link BankTime}, never from the JVM's zone. Fails, in Java code under
 * {@code src/main} (comments excluded), on a no-argument {@code LocalDate.now()}, {@code LocalDateTime.now()} or
 * {@code YearMonth.now()}, on {@code ZoneId.systemDefault()}, on SQL {@code CURRENT_DATE}, and on a
 * {@code @Scheduled} cron without a {@code zone}. Timestamps ({@code Instant.now()}, {@code OffsetDateTime.now()})
 * are instants and stay as they are.
 */
@DisplayName("Z.2 guard — no system-zone dates in src/main")
class NoSystemClockGuardTest {

    private static final Pattern FORBIDDEN = Pattern.compile(
            "\\b(LocalDate|LocalDateTime|YearMonth)\\.now\\(\\s*\\)|ZoneId\\.systemDefault\\(\\)|\\bCURRENT_DATE\\b");
    private static final Pattern CRON = Pattern.compile("@Scheduled\\s*\\(.*\\bcron\\s*=");

    @Test
    @DisplayName("no LocalDate/LocalDateTime/YearMonth.now(), ZoneId.systemDefault(), CURRENT_DATE or unzoned cron")
    void noSystemClock() throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                if (file.getFileName().toString().equals("BankTime.java")) continue;
                List<String> lines = Files.readAllLines(file);
                for (int i = 0; i < lines.size(); i++) {
                    String code = lines.get(i).strip();
                    if (code.startsWith("*") || code.startsWith("/*") || code.startsWith("//")) continue;
                    int comment = code.indexOf("//");
                    if (comment >= 0) code = code.substring(0, comment);
                    boolean unzonedCron = CRON.matcher(code).find() && !code.contains("zone");
                    if (FORBIDDEN.matcher(code).find() || unzonedCron) {
                        found.add(file + ":" + (i + 1) + "  " + lines.get(i).strip());
                    }
                }
            }
        }
        assertThat(found)
                .as("use BankTime.today() / month() / localNow() / utcNow() / zone(), and zone = \"${app.bank.time-zone:Africa/Lagos}\" on a cron — the JVM's zone is UTC in the containers")
                .isEmpty();
    }
}
