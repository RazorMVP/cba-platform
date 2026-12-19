package com.cba.common.time;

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
 * Z.1 guard: business dates come from {@link BankTime}, never from the JVM's zone. Fails on a no-argument
 * {@code LocalDate.now()}, on {@code ZoneId.systemDefault()} and on SQL {@code CURRENT_DATE} in Java code under
 * {@code src/main} (comments excluded). Timestamps ({@code Instant.now()}, {@code OffsetDateTime.now()}) are
 * instants and stay as they are.
 */
@DisplayName("Z.1 guard — no system-zone dates in src/main")
class NoSystemClockGuardTest {

    private static final Pattern FORBIDDEN = Pattern.compile(
            "LocalDate\\.now\\(\\s*\\)|ZoneId\\.systemDefault\\(\\)|\\bCURRENT_DATE\\b");

    @Test
    @DisplayName("no LocalDate.now(), ZoneId.systemDefault() or CURRENT_DATE outside BankTime")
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
                    if (FORBIDDEN.matcher(code).find()) found.add(file + ":" + (i + 1) + "  " + lines.get(i).strip());
                }
            }
        }
        assertThat(found).as("use BankTime.today() / BankTime.zone() / a bound bank date — the JVM's zone is UTC in the containers")
                .isEmpty();
    }
}
