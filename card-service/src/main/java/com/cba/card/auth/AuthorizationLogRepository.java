package com.cba.card.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public interface AuthorizationLogRepository extends JpaRepository<AuthorizationLog, UUID> {

    List<AuthorizationLog> findByCardIdOrderByCreatedAtDesc(UUID cardId);

    /** Velocity rule: count approved transactions for a card within a time window. */
    @Query("""
           SELECT COUNT(a) FROM AuthorizationLog a
           WHERE a.cardId = :cardId
             AND a.responseCode = '00'
             AND a.createdAt >= :since
           """)
    long countApprovedSince(@Param("cardId") UUID cardId, @Param("since") OffsetDateTime since);

    /** Duplicate detection: same amount + merchant within window. */
    @Query("""
           SELECT COUNT(a) > 0 FROM AuthorizationLog a
           WHERE a.cardId     = :cardId
             AND a.amount     = :amount
             AND a.merchantId = :merchantId
             AND a.createdAt  >= :since
             AND a.responseCode = '00'
           """)
    boolean existsDuplicate(@Param("cardId") UUID cardId,
                            @Param("amount") BigDecimal amount,
                            @Param("merchantId") String merchantId,
                            @Param("since") OffsetDateTime since);

    /** Unmatched authorizations older than cutoff (for expiry CoB job). */
    @Query("""
           SELECT a FROM AuthorizationLog a
           WHERE a.responseCode = '00'
             AND a.mti IN ('0100', '0110')
             AND a.createdAt < :cutoff
           """)
    List<AuthorizationLog> findUnmatchedAuthsOlderThan(@Param("cutoff") OffsetDateTime cutoff);

    /**
     * Locks an original authorization for a reversal ({@code FOR UPDATE}) and returns what earlier reversals gave
     * back (card-side minor units) — read from the row, not from an entity already in the persistence context.
     */
    @Query(value = "SELECT reversed_amount FROM authorization_log WHERE id = :id FOR UPDATE", nativeQuery = true)
    BigDecimal lockReversedAmount(@Param("id") UUID id);

    /** Adds a completed reversal to the original's running total (in the reversal's transaction). */
    @org.springframework.data.jpa.repository.Modifying
    @Query(value = "UPDATE authorization_log SET reversed_amount = reversed_amount + :amount WHERE id = :id", nativeQuery = true)
    int addReversedAmount(@Param("id") UUID id, @Param("amount") BigDecimal amount);

    /**
     * Stamps an unresolved hold as resolved — only if no one has (reconciliation, backlog 15d). The
     * condition is the concurrency guard: of two admins retrying the same release, one stamps (1) and the
     * other gets 0 (the backend release itself is idempotent, so the second call did no harm).
     */
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
           UPDATE AuthorizationLog a
              SET a.holdResolvedAt = :at, a.holdResolvedBy = :by, a.holdResolution = :resolution
            WHERE a.id = :id AND a.holdResolvedAt IS NULL
              AND a.responseCode = '91' AND a.holdReference IS NOT NULL
           """)
    int markHoldResolved(@Param("id") UUID id, @Param("at") OffsetDateTime at,
                         @Param("by") String by, @Param("resolution") String resolution);

    /**
     * Idempotency guard for reversals (2.1 PR B): has a 0400 with this STAN already reversed this original?
     * Keyed on the original, not the reversal's DE7 — a repeat (0401) carries a new DE7. A 0400 from before V26
     * has no {@code reversalOf}: it counts when it is the card's, has the STAN and is recent.
     */
    @Query("""
            SELECT COUNT(a) > 0 FROM AuthorizationLog a
            WHERE a.cardId = :cardId AND a.stan = :stan AND a.mti = '0400'
              AND (a.reversalOf = :originalId OR (a.reversalOf IS NULL AND a.createdAt >= :since))
           """)
    boolean reversalRecorded(@Param("cardId") UUID cardId, @Param("stan") String stan,
                             @Param("originalId") UUID originalId, @Param("since") OffsetDateTime since);

    /** Authorizations of the card with this STAN and DE7 transmission date/time — what DE90 names. */
    @Query("""
            SELECT a FROM AuthorizationLog a
            WHERE a.cardId = :cardId AND a.stan = :stan AND a.mti <> '0400' AND a.transmissionDateTime = :de7
            ORDER BY a.createdAt DESC
           """)
    java.util.List<AuthorizationLog> findByTransmission(@Param("cardId") UUID cardId, @Param("stan") String stan,
                                                        @Param("de7") String de7);

    /**
     * Recent authorizations of the card with this STAN, at this terminal when both are known. With
     * {@code legacyOnly}, only rows without a DE7 (from before V26): when DE90 names a DE7, a row with another
     * DE7 is another transaction.
     */
    @Query("""
            SELECT a FROM AuthorizationLog a
            WHERE a.cardId = :cardId AND a.stan = :stan AND a.mti <> '0400' AND a.createdAt >= :since
              AND (:terminalId IS NULL OR a.terminalId IS NULL OR a.terminalId = :terminalId)
              AND (:legacyOnly = false OR a.transmissionDateTime IS NULL)
            ORDER BY a.createdAt DESC
           """)
    java.util.List<AuthorizationLog> findRecentByStan(@Param("cardId") UUID cardId, @Param("stan") String stan,
                                                      @Param("terminalId") String terminalId,
                                                      @Param("legacyOnly") boolean legacyOnly,
                                                      @Param("since") OffsetDateTime since);

    /**
     * The authorization a reversal reverses (2.1 PR B). By DE90's STAN and DE7 when DE90 carries them — exact,
     * whatever other row shares the STAN; otherwise the newest of the card's authorizations with that STAN at
     * the reversal's terminal since {@code since} (a STAN is six digits per terminal and wraps). Was: the newest
     * row of the card with that STAN, ever, from any terminal.
     */
    default java.util.Optional<AuthorizationLog> findOriginal(UUID cardId, String stan, String de7,
                                                              String terminalId, OffsetDateTime since) {
        if (de7 != null) {
            var exact = findByTransmission(cardId, stan, de7);
            if (!exact.isEmpty()) return java.util.Optional.of(exact.get(0));
        }
        return findRecentByStan(cardId, stan, terminalId, de7 != null, since).stream().findFirst();
    }
}
