package com.cba.account.term;

import com.cba.account.Account;
import com.cba.common.audit.AuditableEntity;
import com.cba.product.LockInFrequencyType;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * The term of a term (fixed) deposit: an {@link Account} of type FIXED_DEPOSIT holds the money, this row holds what
 * makes it a term deposit — principal, the rate booked when it opened, start and maturity date, what happens at
 * maturity, and the interest accrued so far. Apache Fineract's design ({@code m_deposit_account_term_and_preclosure},
 * keyed by the savings account; decision D3a of A.2).
 *
 * <p>Interest accrues daily to Interest Payable (GL 2003) and is owed, not paid, until maturity or pre-closure
 * (IFRS 9 §4.2.1, amortised cost). An account has at most one live term (PENDING or ACTIVE); a renewal (3b) closes
 * one row and opens the next.
 */
@Entity
@Table(name = "deposit_account_terms")
@Getter
@Setter
@NoArgsConstructor
public class DepositAccountTerm extends AuditableEntity {

    public enum Status {
        /** Opened, not funded yet: the term starts on activation. */
        PENDING,
        /** Funded and running: the account takes no money in or out (TERM_DEPOSIT_LOCKED). */
        ACTIVE,
        MATURED,
        PRE_CLOSED,
        /** Matured and rolled into a new term on the same account. */
        RENEWED
    }

    /** What happens at maturity (D1a; Fineract's {@code DepositAccountOnClosureType}). */
    public enum MaturityInstruction {
        /** The money stays in the account, now free to withdraw. */
        HOLD,
        /** Principal and net interest move to another account of the customer; the deposit account closes. */
        TRANSFER_TO_SAVINGS,
        /** The principal starts a new term; net interest moves to another account, or stays. */
        RENEW_PRINCIPAL,
        /** Principal and net interest start a new term together. */
        RENEW_PRINCIPAL_AND_INTEREST
    }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "tenant_id")
    private UUID tenantId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "account_id", nullable = false)
    private Account account;

    @Column(name = "principal", nullable = false, precision = 19, scale = 4)
    private BigDecimal principal;

    /** Nominal annual rate in percent, fixed when the deposit opened. */
    @Column(name = "booked_rate", nullable = false, precision = 8, scale = 4)
    private BigDecimal bookedRate;

    /** The rate chart {@code bookedRate} came from; null when it is the product's rate (deposit open items R). */
    @Column(name = "rate_chart_id")
    private UUID rateChartId;

    @Column(name = "deposit_period", nullable = false)
    private int depositPeriod;

    @Enumerated(EnumType.STRING)
    @Column(name = "deposit_period_type", nullable = false, length = 10)
    private LockInFrequencyType depositPeriodType;

    @Column(name = "start_date")
    private LocalDate startDate;

    @Column(name = "maturity_date")
    private LocalDate maturityDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "maturity_instruction", nullable = false, length = 30)
    private MaturityInstruction maturityInstruction;

    /** Where TRANSFER_TO_SAVINGS / RENEW_PRINCIPAL send the money: an account of the same customer and currency. */
    @Column(name = "maturity_target_account_id")
    private UUID maturityTargetAccountId;

    @Column(name = "interest_accrued", nullable = false, precision = 19, scale = 4)
    private BigDecimal interestAccrued = BigDecimal.ZERO;

    /** The last day whose interest is in {@link #interestAccrued}; the start date until the first night. */
    @Column(name = "interest_accrued_through")
    private LocalDate interestAccruedThrough;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status = Status.PENDING;

    @Column(name = "renewal_count", nullable = false)
    private int renewalCount;

    /** When the term ended: its maturity date, or the pre-closure date (3c). Null while it runs. */
    @Column(name = "closed_on")
    private LocalDate closedOn;

    /** The rate the interest was paid at: the booked rate at maturity, the penal rate on pre-closure (3c). */
    @Column(name = "paid_rate", precision = 8, scale = 4)
    private BigDecimal paidRate;

    // ── Recurring deposits (PR 3e) ──────────────────────────────────────────────────────────────────────────────
    // Set together, for a RECURRING_DEPOSIT account only. Its principal is what has been paid in so far.

    /** The amount due each period, fixed when the deposit opened. */
    @Column(name = "instalment_amount", precision = 19, scale = 4)
    private BigDecimal instalmentAmount;

    /** An instalment falls due every recurringFrequency × recurringFrequencyType, copied from the product at opening. */
    @Column(name = "recurring_frequency")
    private Integer recurringFrequency;

    @Enumerated(EnumType.STRING)
    @Column(name = "recurring_frequency_type", length = 10)
    private LockInFrequencyType recurringFrequencyType;

    // ── Interest payout (deposit open items P1a) ────────────────────────────────────────────────────────────────

    /** When interest is paid: at maturity, or monthly / quarterly to {@link #interestPayoutAccountId}. */
    @Enumerated(EnumType.STRING)
    @Column(name = "interest_payout", nullable = false, length = 20)
    private com.cba.product.InterestPayoutFrequency interestPayout = com.cba.product.InterestPayoutFrequency.AT_MATURITY;

    /** Where periodic payouts go: another account of the same customer and currency, not a term deposit. */
    @Column(name = "interest_payout_account_id")
    private UUID interestPayoutAccountId;

    /** Gross interest already paid out; Interest Payable (2003) owes {@code interestAccrued − interestPaid}. */
    @Column(name = "interest_paid", nullable = false, precision = 19, scale = 4)
    private BigDecimal interestPaid = BigDecimal.ZERO;

    /** Withholding tax taken from the payouts so far (given back in part on pre-closure, P3a). */
    @Column(name = "interest_tax_withheld", nullable = false, precision = 19, scale = 4)
    private BigDecimal interestTaxWithheld = BigDecimal.ZERO;

    /** The last payout date handled — paid, or kept accrued because it couldn't be paid. Null before the first. */
    @Column(name = "interest_paid_through")
    private LocalDate interestPaidThrough;

    /** Interest accrued and not yet paid out: what the next payout, maturity or pre-closure settles. */
    public BigDecimal interestOwed() {
        return interestAccrued.subtract(interestPaid);
    }

    /** A recurring deposit: paid in by instalments, interest earned on each payment from the day it arrived. */
    public boolean isRecurring() {
        return instalmentAmount != null;
    }
}
