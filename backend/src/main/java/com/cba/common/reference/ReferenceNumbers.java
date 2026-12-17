package com.cba.common.reference;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Issues business references — customer numbers, loan numbers, payment, transaction, hold, teller
 * cash and fraud case references — from PostgreSQL sequences (2.1, cont. 104).
 *
 * <p>They were built from the clock in milliseconds, an in-memory counter or a few random
 * characters: two writes in the same millisecond, a restart or enough volume gave a duplicate (a
 * unique-constraint 500 on customers, loans, payments, teller cash and fraud cases). A sequence never
 * repeats, takes no lock and is shared by every pod.
 *
 * <p>{@code nextval} is outside any transaction: a request that rolls back leaves a gap. None of these
 * references has to be gap-free (decision D1a); a gap-free counter would serialise every payment.
 * Never build a business reference any other way — add a {@link ReferenceKind} and its sequence.
 */
@Component
@RequiredArgsConstructor
public class ReferenceNumbers {

    private final JdbcTemplate jdbc;

    public String next(ReferenceKind kind) {
        // Bound, never concatenated (the name only ever comes from the enum, but SQL is never built from strings).
        Long n = jdbc.queryForObject("SELECT nextval(CAST(? AS regclass))", Long.class, kind.sequence());
        if (n == null) throw new IllegalStateException("sequence " + kind.sequence() + " returned no value");
        return kind.format(n);
    }
}
