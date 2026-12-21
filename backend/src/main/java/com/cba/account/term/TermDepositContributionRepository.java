package com.cba.account.term;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public interface TermDepositContributionRepository extends JpaRepository<TermDepositContribution, UUID> {

    /** A recurring deposit's payments, oldest first: interest runs on each from its own date (PR 3e, R4a). */
    List<TermDepositContribution> findByTermIdOrderByPaidOnAscCreatedAtAsc(UUID termId);

    /** What has been paid into a recurring deposit's term so far. */
    @Query("SELECT COALESCE(SUM(c.amount), 0) FROM TermDepositContribution c WHERE c.termId = :termId")
    BigDecimal sumAmountByTermId(@Param("termId") UUID termId);
}
