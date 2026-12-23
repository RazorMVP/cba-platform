package com.cba.charge;

import com.cba.common.audit.AuditableEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A regulator's cap on one kind of loan fee, in force from {@code effectiveFrom} to {@code effectiveTo} (open-ended
 * when null) — L.4. A charge is checked against the rule in force on its date, so a revision of the rules is a new row
 * with a start date and the old one ended; a rule in force or past keeps its numbers.
 */
@Entity
@Table(name = "charge_caps")
@Getter
@Setter
@NoArgsConstructor
public class ChargeCap extends AuditableEntity {

    /** Which loans a rule applies to: those in the bank's functional currency, the others, or both. */
    public enum CurrencyScope { LOCAL, FOREIGN, ANY }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "tenant_id")
    private UUID tenantId;

    @Enumerated(EnumType.STRING)
    @Column(name = "category", nullable = false, length = 30)
    private RegulatoryCategory category;

    @Enumerated(EnumType.STRING)
    @Column(name = "currency_scope", nullable = false, length = 10)
    private CurrencyScope currencyScope;

    /** Per cent of the category's base; for {@code PENAL_CHARGE}, per month of the unpaid amount. */
    @Column(name = "max_percent", nullable = false, precision = 9, scale = 4)
    private BigDecimal maxPercent;

    /** {@code PENAL_CHARGE} only: days after a due date before any penal charge. */
    @Column(name = "grace_days")
    private Integer graceDays;

    @Column(name = "effective_from", nullable = false)
    private LocalDate effectiveFrom;

    @Column(name = "effective_to")
    private LocalDate effectiveTo;

    /** Where the rule comes from, e.g. "CBN Guide to Charges 2020, §2.2.1". */
    @Column(name = "source", nullable = false, length = 200)
    private String source;

    public boolean inForceOn(LocalDate date) {
        return !effectiveFrom.isAfter(date) && (effectiveTo == null || !effectiveTo.isBefore(date));
    }

    /** True when this rule and {@code [from, to]} (open-ended when {@code to} is null) share a day. */
    public boolean overlaps(LocalDate from, LocalDate to) {
        boolean startsBeforeOtherEnds = to == null || !effectiveFrom.isAfter(to);
        boolean otherStartsBeforeThisEnds = effectiveTo == null || !from.isAfter(effectiveTo);
        return startsBeforeOtherEnds && otherStartsBeforeThisEnds;
    }

    public boolean appliesTo(CurrencyScope loanScope) {
        return currencyScope == CurrencyScope.ANY || currencyScope == loanScope;
    }

    /** Two scopes share loans when either is ANY or they are the same. */
    public static boolean scopesOverlap(CurrencyScope a, CurrencyScope b) {
        return a == CurrencyScope.ANY || b == CurrencyScope.ANY || a == b;
    }
}
