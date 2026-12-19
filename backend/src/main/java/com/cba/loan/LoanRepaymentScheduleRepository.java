package com.cba.loan;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@Repository
public interface LoanRepaymentScheduleRepository extends JpaRepository<LoanRepaymentSchedule, UUID> {

    @Query("SELECT COUNT(s) FROM LoanRepaymentSchedule s WHERE s.dueDate >= :start AND s.dueDate <= :end")
    long countDueBetween(LocalDate start, LocalDate end);

    @Query("SELECT COUNT(s) FROM LoanRepaymentSchedule s WHERE s.dueDate >= :start AND s.dueDate <= :end AND s.status IN ('PAID', 'WAIVED')")
    long countPaidBetween(LocalDate start, LocalDate end);

    /**
     * Instalments falling due between the dates as {@code [currencyCode, sum due, sum paid]}, one
     * row per currency — a loan's currency is its product's. Amounts are added only within one
     * currency (C.2).
     */
    @Query("SELECT s.loan.product.currencyCode, COALESCE(SUM(s.totalDue), 0), COALESCE(SUM(s.totalPaid), 0) "
            + "FROM LoanRepaymentSchedule s WHERE s.dueDate >= :start AND s.dueDate <= :end "
            + "GROUP BY s.loan.product.currencyCode")
    List<Object[]> sumDueAndCollectedByCurrencyBetween(LocalDate start, LocalDate end);

    /*
     * Overdue = fallen due before today and not settled (a partly paid instalment is still
     * overdue), on an open loan. Derived from the due date, like Fineract: nothing stores
     * status OVERDUE, so these queries must not filter on it (they returned nothing while
     * they did).
     */

    @Query("SELECT COUNT(s) FROM LoanRepaymentSchedule s WHERE s.dueDate < :today "
            + "AND s.status NOT IN ('PAID', 'WAIVED') AND s.loan.status IN ('ACTIVE', 'IN_ARREARS')")
    long countOverdue(LocalDate today);

    /** Overdue amount per currency as {@code [currencyCode, sum]} (C.2). */
    @Query("SELECT s.loan.product.currencyCode, COALESCE(SUM(s.totalDue - s.totalPaid), 0) "
            + "FROM LoanRepaymentSchedule s WHERE s.dueDate < :today "
            + "AND s.status NOT IN ('PAID', 'WAIVED') AND s.loan.status IN ('ACTIVE', 'IN_ARREARS') "
            + "GROUP BY s.loan.product.currencyCode")
    List<Object[]> sumOverdueBalanceByCurrency(LocalDate today);
}
