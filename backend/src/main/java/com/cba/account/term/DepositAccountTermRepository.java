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

    /** Whether any deposit booked its rate from this chart (deposit open items R). */
    boolean existsByRateChartId(UUID rateChartId);

    /** CoB reader: accrual changes amounts, never status, so paging is stable. */
    Page<DepositAccountTerm> findByStatus(DepositAccountTerm.Status status, Pageable pageable);

    /** Running terms whose maturity date has come (PR 3b): the nightly maturity job's work, oldest first. */
    @org.springframework.data.jpa.repository.Query("""
            SELECT t.id FROM DepositAccountTerm t
            WHERE t.status = com.cba.account.term.DepositAccountTerm.Status.ACTIVE AND t.maturityDate <= :date
            ORDER BY t.maturityDate, t.id""")
    java.util.List<UUID> findIdsDueForMaturity(@org.springframework.data.repository.query.Param("date") java.time.LocalDate date);

    /** Running terms that pay interest monthly or quarterly (deposit open items P): the nightly payout step's work. */
    @org.springframework.data.jpa.repository.Query("SELECT t.id FROM DepositAccountTerm t"
            + " WHERE t.status = com.cba.account.term.DepositAccountTerm.Status.ACTIVE"
            + " AND t.interestPayout <> com.cba.product.InterestPayoutFrequency.AT_MATURITY"
            + " ORDER BY t.startDate, t.id")
    java.util.List<UUID> findIdsPayingPeriodically();

    /**
     * Running recurring deposits whose account is ACTIVE and whose product sends instalment reminders (deposit open
     * items N1a): the 08:00 reminder run's work. A frozen or dormant deposit can't take a payment, so it isn't
     * reminded to make one.
     */
    @org.springframework.data.jpa.repository.Query("SELECT t.id FROM DepositAccountTerm t"
            + " WHERE t.status = com.cba.account.term.DepositAccountTerm.Status.ACTIVE"
            + " AND t.account.accountType = com.cba.account.AccountType.RECURRING_DEPOSIT"
            + " AND t.account.status = com.cba.account.AccountStatus.ACTIVE"
            + " AND t.account.product.instalmentReminderDays IS NOT NULL"
            + " ORDER BY t.startDate, t.id")
    java.util.List<UUID> findIdsForInstalmentReminders();
}
