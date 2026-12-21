package com.cba.account;


import com.cba.common.time.BankTime;
import com.cba.common.audit.AuditableEntity;
import com.cba.customer.Customer;
import com.cba.product.DepositProduct;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "accounts")
@Getter
@Setter
@NoArgsConstructor
public class Account extends AuditableEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "tenant_id")
    private UUID tenantId;

    @Column(name = "account_number", unique = true, nullable = false, length = 25)
    private String accountNumber;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "customer_id", nullable = false)
    private Customer customer;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "product_id", nullable = false)
    private DepositProduct product;

    @Enumerated(EnumType.STRING)
    @Column(name = "account_type", nullable = false, length = 30)
    private AccountType accountType;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private AccountStatus status = AccountStatus.SUBMITTED;

    @Column(name = "balance", nullable = false, precision = 19, scale = 4)
    private BigDecimal balance = BigDecimal.ZERO;

    @Column(name = "currency_code", nullable = false, length = 3)
    private String currencyCode;

    @Column(name = "opened_date", nullable = false)
    private LocalDate openedDate = BankTime.today();

    @Column(name = "closed_date")
    private LocalDate closedDate;

    @Column(name = "last_transaction_date")
    private LocalDate lastTransactionDate;

    /**
     * Savings interest earned and owed (GL 2003), not yet credited to the balance (V83, plan deposit-open-items W1a).
     * Credited, net of withholding tax, at the end of the product's posting period.
     */
    @Column(name = "interest_accrued", nullable = false, precision = 19, scale = 4)
    private BigDecimal interestAccrued = BigDecimal.ZERO;

    /** The last night savings interest was accrued; null = accrue one night (accounts from before V83). */
    @Column(name = "interest_accrued_through")
    private LocalDate interestAccruedThrough;

    /**
     * Opened with a term ({@code deposit_account_terms}, PR 3a): its balance is a time deposit (GL 2002), it earns
     * no savings interest, and while the term runs no money moves in or out except through the term itself.
     * FIXED_DEPOSIT accounts opened before 3a are false and keep behaving as savings accounts.
     */
    @Column(name = "term_deposit", nullable = false)
    private boolean termDeposit;

    public void credit(BigDecimal amount) {
        this.balance = this.balance.add(amount);
        this.lastTransactionDate = BankTime.today();
    }

    /**
     * Debit validates against effectiveAvailable (total - holds - product floor).
     * Callers must compute effectiveAvailable using {@link #computeEffectiveFloor()}.
     */
    public void debit(BigDecimal amount, BigDecimal effectiveAvailable) {
        if (effectiveAvailable.subtract(amount).compareTo(BigDecimal.ZERO) < 0) {
            throw new com.cba.common.exception.CbaException(
                "INSUFFICIENT_BALANCE",
                "Insufficient available balance in account " + accountNumber +
                " (effective available: " + effectiveAvailable + ")",
                org.springframework.http.HttpStatus.BAD_REQUEST
            );
        }
        this.balance = this.balance.subtract(amount);
        this.lastTransactionDate = BankTime.today();
    }

    /**
     * Returns the effective balance floor for this account's product.
     * Negative for overdraft-enabled products (balance may go negative up to the limit).
     * Positive for products with a minimum balance requirement.
     */
    public BigDecimal computeEffectiveFloor() {
        if (product == null) return BigDecimal.ZERO;
        if (product.isAllowOverdraft() && product.getOverdraftLimit() != null) {
            return product.getOverdraftLimit().negate();
        }
        return product.getMinimumBalance() != null ? product.getMinimumBalance() : BigDecimal.ZERO;
    }
}
