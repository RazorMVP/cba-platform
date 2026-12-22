package com.cba.product;

import com.cba.deposit.AccountApplicationRules;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/**
 * One band of a rate chart (R1a): terms over {@code termOver} up to and including {@code termUpTo} (in the chart's
 * term type; no upper limit when null) and, optionally, amounts over {@code amountOver} up to and including
 * {@code amountUpTo}. "Over X, up to Y" leaves no gap between neighbouring bands, whatever unit a deposit's term is in.
 */
@Entity
@Table(name = "deposit_rate_slabs")
@Getter
@Setter
@NoArgsConstructor
public class DepositRateSlab {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "chart_id", nullable = false)
    private DepositRateChart chart;

    @Column(name = "position", nullable = false)
    private int position;

    @Column(name = "term_over", nullable = false)
    private int termOver;

    @Column(name = "term_up_to")
    private Integer termUpTo;

    @Column(name = "amount_over", precision = 19, scale = 4)
    private BigDecimal amountOver;

    @Column(name = "amount_up_to", precision = 19, scale = 4)
    private BigDecimal amountUpTo;

    @Column(name = "annual_rate", nullable = false, precision = 8, scale = 4)
    private BigDecimal annualRate;

    public DepositRateSlab(int termOver, Integer termUpTo, BigDecimal amountOver, BigDecimal amountUpTo,
                           BigDecimal annualRate) {
        this.termOver = termOver;
        this.termUpTo = termUpTo;
        this.amountOver = amountOver;
        this.amountUpTo = amountUpTo;
        this.annualRate = annualRate;
    }

    /**
     * Whether a term starting on {@code start} and ending on {@code end} falls in this band. Compared by the date the
     * term ends, as the product's term range is ({@link AccountApplicationRules#requireTermWithin}): 90 DAYS from
     * 1 January ends on 1 April, which is "up to 3 MONTHS".
     */
    public boolean matchesTerm(LocalDate start, LocalDate end, LockInFrequencyType termType) {
        boolean overLower = end.isAfter(AccountApplicationRules.endOf(start, termOver, termType));
        boolean withinUpper = termUpTo == null || !end.isAfter(AccountApplicationRules.endOf(start, termUpTo, termType));
        return overLower && withinUpper;
    }

    public boolean matchesAmount(BigDecimal amount) {
        boolean overLower = amountOver == null || amount.compareTo(amountOver) > 0;
        boolean withinUpper = amountUpTo == null || amount.compareTo(amountUpTo) <= 0;
        return overLower && withinUpper;
    }

    /** True when some deposit could fall in both bands: their term bands and their amount bands both meet. */
    public boolean overlaps(DepositRateSlab other) {
        boolean terms = termOver < upper(other.termUpTo) && other.termOver < upper(termUpTo);
        BigDecimal lowA = amountOver == null ? BigDecimal.ZERO : amountOver;
        BigDecimal lowB = other.amountOver == null ? BigDecimal.ZERO : other.amountOver;
        boolean amounts = (other.amountUpTo == null || lowA.compareTo(other.amountUpTo) < 0)
                && (amountUpTo == null || lowB.compareTo(amountUpTo) < 0);
        return terms && amounts;
    }

    private static long upper(Integer upTo) {
        return upTo == null ? Long.MAX_VALUE : upTo;
    }

    /** Same bands and rate (tells whether an update rewrites a chart that deposits were booked from). */
    public boolean sameAs(DepositRateSlab other) {
        return termOver == other.termOver
                && Objects.equals(termUpTo, other.termUpTo)
                && sameAmount(amountOver, other.amountOver)
                && sameAmount(amountUpTo, other.amountUpTo)
                && annualRate.compareTo(other.annualRate) == 0;
    }

    private static boolean sameAmount(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }
}
