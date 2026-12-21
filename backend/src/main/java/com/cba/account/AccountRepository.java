package com.cba.account;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface AccountRepository extends JpaRepository<Account, UUID> {

    Optional<Account> findByAccountNumber(String accountNumber);

    Page<Account> findByCustomerId(UUID customerId, Pageable pageable);

    /** Every account of a customer, in account-number order — for Open Banking, which lists them all (no paging). */
    java.util.List<Account> findByCustomerIdOrderByAccountNumberAsc(UUID customerId);

    Page<Account> findByStatus(AccountStatus status, Pageable pageable);

    /** Accounts in any of {@code statuses} — the savings interest step reads ACTIVE, FROZEN and DORMANT ones (W3a). */
    Page<Account> findByStatusIn(java.util.Collection<AccountStatus> statuses, Pageable pageable);

    Page<Account> findByCustomerIdAndStatus(UUID customerId, AccountStatus status, Pageable pageable);

    Page<Account> findByAccountType(AccountType accountType, Pageable pageable);

    Page<Account> findByCustomerIdAndAccountType(UUID customerId, AccountType accountType, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM Account a WHERE a.id = :id")
    Optional<Account> findByIdWithLock(UUID id);

    @Query("SELECT COALESCE(SUM(a.balance), 0) FROM Account a WHERE a.customer.id = :customerId AND a.status = 'ACTIVE'")
    java.math.BigDecimal sumActiveBalanceByCustomer(UUID customerId);

    long countByStatus(AccountStatus status);

    /**
     * IDs of ACTIVE accounts with no transactions since the cutoff date. Used by the
     * nightly dormancy CoB job, which snapshots the IDs up front: the job moves each
     * account out of ACTIVE, so a paged read over this query would skip accounts.
     */
    @Query("SELECT a.id FROM Account a WHERE a.status = com.cba.account.AccountStatus.ACTIVE " +
           "AND (a.lastTransactionDate IS NULL OR a.lastTransactionDate < :cutoffDate) " +
           "AND a.openedDate < :cutoffDate " +
           // A running term deposit is untouched by design: it isn't dormant (PR 3a).
           "AND NOT EXISTS (SELECT 1 FROM com.cba.account.term.DepositAccountTerm t " +
           "                WHERE t.account = a AND t.status = com.cba.account.term.DepositAccountTerm.Status.ACTIVE) " +
           "ORDER BY a.id")
    java.util.List<UUID> findDormancyCandidateIds(LocalDate cutoffDate);

    // ── Deposit analytics ─────────────────────────────────────────────

    /**
     * Active accounts as {@code [currencyCode, accountType, count, sum of balances]}, one row per
     * currency and type. Balances are only ever added within one currency (C.2): a sum of naira
     * and dollars is not an amount in any currency.
     */
    @Query("SELECT a.currencyCode, a.accountType, COUNT(a), COALESCE(SUM(a.balance), 0) FROM Account a "
            + "WHERE a.status = 'ACTIVE' GROUP BY a.currencyCode, a.accountType")
    java.util.List<Object[]> countAndSumByCurrencyAndType();

    @Query("SELECT COUNT(a) FROM Account a WHERE a.openedDate >= :start AND a.openedDate <= :end")
    long countOpenedBetween(LocalDate start, LocalDate end);

    /** Whether any record uses this product — its currency can't change after that (C.1). */
    boolean existsByProductId(java.util.UUID productId);
}
