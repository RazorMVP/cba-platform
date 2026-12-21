package com.cba.account.term;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * One payment into a recurring deposit (PR 3e): interest is earned on it from {@code paidOn} (R4a). Written in the
 * same transaction as the credit it records; never changed afterwards.
 */
@Entity
@Table(name = "term_deposit_contributions")
@Getter
@Setter
@NoArgsConstructor
public class TermDepositContribution {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "tenant_id")
    private UUID tenantId;

    @Column(name = "term_id", nullable = false)
    private UUID termId;

    @Column(name = "paid_on", nullable = false)
    private LocalDate paidOn;

    @Column(name = "amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    /** The credit on the deposit account that brought the money in. */
    @Column(name = "transaction_id")
    private UUID transactionId;

    @Version
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();

    public TermDepositContribution(UUID termId, LocalDate paidOn, BigDecimal amount, UUID transactionId) {
        this.termId = termId;
        this.paidOn = paidOn;
        this.amount = amount;
        this.transactionId = transactionId;
    }
}
