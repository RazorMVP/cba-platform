package com.cba.card.common;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Numbers card-service issues, drawn from PostgreSQL sequences (V25; 2.1, cont. 104) instead of an
 * in-memory counter: bureau batch numbers (a counter that restarted at 1 repeated a UNIQUE
 * {@code batch_ref} after any restart the same day) and the terminal simulator's STAN.
 *
 * <p>Card numbers and DPANs are <b>not</b> drawn from here: a sequential card number lets whoever holds
 * one card enumerate its neighbours. They are random (SecureRandom) and redrawn on a hash collision.
 *
 * <p>{@code nextval} never repeats and is shared by every pod; a rolled-back request leaves a gap.
 */
@Component
@RequiredArgsConstructor
public class CardSequences {

    public enum Kind {
        BUREAU_BATCH("bureau_batch_seq"),
        /** 1–999999, cycling — a STAN is six digits and wraps (ISO 8583 DE11). */
        TERMINAL_STAN("terminal_stan_seq");

        private final String sequence;

        Kind(String sequence) {
            this.sequence = sequence;
        }
    }

    private final JdbcTemplate jdbc;

    public long next(Kind kind) {
        // Bound, never concatenated (the name only ever comes from the enum, but SQL is never built from strings).
        Long n = jdbc.queryForObject("SELECT nextval(CAST(? AS regclass))", Long.class, kind.sequence);
        if (n == null) throw new IllegalStateException("sequence " + kind.sequence + " returned no value");
        return n;
    }
}
