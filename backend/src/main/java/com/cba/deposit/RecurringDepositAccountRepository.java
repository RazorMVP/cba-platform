package com.cba.deposit;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface RecurringDepositAccountRepository extends JpaRepository<RecurringDepositAccount, UUID> {
    Page<RecurringDepositAccount> findByCustomerId(UUID customerId, Pageable pageable);
    Page<RecurringDepositAccount> findByStatus(RecurringDepositAccount.Status status, Pageable pageable);

    /** Whether any record uses this product — its currency can't change after that (C.1). */
    boolean existsByProductId(java.util.UUID productId);
}
