package com.cba.card.common;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Numbers card-service issues, drawn from PostgreSQL sequences (V25; 2.1, cont. 104) instead of an
 * in-memory counter or random digits: bureau batch numbers (a counter that restarted at 1 repeated a
 * UNIQUE {@code batch_ref} after any restart the same day), the account part of BaaS-issued card
 * numbers and of DPANs (random digits collided on UNIQUE {@code pan_hash}/{@code dpan_hash}), and the
 * terminal simulator's STAN.
 *
 * <p>{@code nextval} never repeats and is shared by every pod; a rolled-back request leaves a gap.
 */
@Component
@RequiredArgsConstructor
public class CardSequences {

    public enum Kind {
        BUREAU_BATCH("bureau_batch_seq"),
        CARD_NUMBER("card_number_seq"),
        TOKEN_NUMBER("token_number_seq"),
        /** 1–999999, cycling — a STAN is six digits and wraps (ISO 8583 DE11). */
        TERMINAL_STAN("terminal_stan_seq");

        private final String sequence;

        Kind(String sequence) {
            this.sequence = sequence;
        }
    }

    private final JdbcTemplate jdbc;

    public long next(Kind kind) {
        // The sequence name comes from the enum, never from input.
        Long n = jdbc.queryForObject("SELECT nextval('" + kind.sequence + "')", Long.class);
        if (n == null) throw new IllegalStateException("sequence " + kind.sequence + " returned no value");
        return n;
    }
}
