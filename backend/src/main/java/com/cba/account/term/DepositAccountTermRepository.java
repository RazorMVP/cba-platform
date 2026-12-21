package com.cba.account.term;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

public interface DepositAccountTermRepository extends JpaRepository<DepositAccountTerm, UUID> {

    /** The account's live term (PENDING or ACTIVE); at most one exists (V77 partial unique index). */
    Optional<DepositAccountTerm> findFirstByAccountIdAndStatusIn(UUID accountId, Collection<DepositAccountTerm.Status> statuses);

    /** The account's most recent term, whatever its status. */
    Optional<DepositAccountTerm> findFirstByAccountIdOrderByCreatedAtDesc(UUID accountId);

    boolean existsByAccountIdAndStatus(UUID accountId, DepositAccountTerm.Status status);

    /** CoB reader: accrual changes amounts, never status, so paging is stable. */
    Page<DepositAccountTerm> findByStatus(DepositAccountTerm.Status status, Pageable pageable);
}
