package com.cba.loan;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface LoanRepository extends JpaRepository<Loan, UUID> {

    Page<Loan> findByCustomerId(UUID customerId, Pageable pageable);

    Page<Loan> findByStatus(LoanStatus status, Pageable pageable);

    Page<Loan> findByCustomerIdAndStatus(UUID customerId, LoanStatus status, Pageable pageable);

    Page<Loan> findByStatusIn(List<LoanStatus> statuses, Pageable pageable);

    /** Ids only, so a CoB job can process each loan in its own transaction. */
    @Query("SELECT l.id FROM Loan l WHERE l.status IN :statuses ORDER BY l.id")
    List<UUID> findIdsByStatusIn(java.util.Collection<LoanStatus> statuses);

    /** The loan, row-locked until the transaction ends (L.1: re-rounding a running loan's schedule). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT l FROM Loan l WHERE l.id = :id")
    Optional<Loan> findByIdForUpdate(@Param("id") UUID id);

    /** Per currency and IFRS 9 stage: [currency, stage, loans, principal, loss allowance, prudential provision]. */
    @Query("SELECT l.product.currencyCode, l.eclStage, COUNT(l), SUM(l.outstandingBalance), " +
           "SUM(l.lossAllowance), SUM(l.prudentialProvision) FROM Loan l WHERE l.status IN :statuses " +
           "GROUP BY l.product.currencyCode, l.eclStage ORDER BY l.product.currencyCode, l.eclStage")
    List<Object[]> provisionTotals(java.util.Collection<LoanStatus> statuses);

    long countByStatus(LoanStatus status);

    /**
     * Loans in arrears whose oldest unsettled instalment fell due in [from, to): one bucket
     * per loan, by {@code overdueSince} as the arrears run keeps it (with days past due).
     */
    @Query("SELECT COUNT(l) FROM Loan l WHERE l.status = 'IN_ARREARS' " +
           "AND l.overdueSince >= :from AND l.overdueSince < :to")
    long countInArrearsOverdueSinceBetween(LocalDate from, LocalDate to);

    @Query("SELECT COUNT(l) FROM Loan l WHERE l.status = 'IN_ARREARS' AND l.overdueSince < :before")
    long countInArrearsOverdueSinceBefore(LocalDate before);

    /** Whether any record uses this product — its currency can't change after that (C.1). */
    boolean existsByProductId(java.util.UUID productId);

    // ── Loans through a group (G.1). Groups are read by SQL: the group package depends on loans, not the reverse.

    List<Loan> findByGroupIdOrderByLoanAccountNumberAsc(UUID groupId);

    List<Loan> findByGroupIdAndStatusIn(UUID groupId, List<LoanStatus> statuses);

    boolean existsByGroupIdAndCustomerIdAndStatusIn(UUID groupId, UUID customerId, List<LoanStatus> statuses);

    @Query(value = "SELECT status FROM groups WHERE id = :groupId", nativeQuery = true)
    Optional<String> groupStatus(@Param("groupId") UUID groupId);

    @Query(value = "SELECT name FROM groups WHERE id = :groupId", nativeQuery = true)
    Optional<String> groupName(@Param("groupId") UUID groupId);

    /**
     * The borrower's membership of the group (true = active; empty = never a member), the row locked until the
     * transaction ends: a loan through the group and the member's removal take the same lock, so neither can slip
     * past the other's check.
     */
    @Query(value = "SELECT is_active FROM group_members WHERE group_id = :groupId AND customer_id = :customerId FOR UPDATE",
            nativeQuery = true)
    Optional<Boolean> lockGroupMembership(@Param("groupId") UUID groupId, @Param("customerId") UUID customerId);
}
