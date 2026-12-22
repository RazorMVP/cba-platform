package com.cba.product;

import com.cba.common.audit.AuditableEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A term deposit product's rate chart (deposit open items R, R1a — Fineract's model): the annual rate for each band of
 * terms and amounts, in force from {@code effectiveFrom} to {@code effectiveTo} (open-ended when null). The rate a
 * deposit books is read from the chart in force on its opening (or renewal) date; it never changes afterwards.
 */
@Entity
@Table(name = "deposit_rate_charts")
@Getter
@Setter
@NoArgsConstructor
public class DepositRateChart extends AuditableEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "tenant_id")
    private UUID tenantId;

    @Column(name = "product_id", nullable = false)
    private UUID productId;

    @Column(name = "name", nullable = false, length = 100)
    private String name;

    /** The unit of every slab's term band. */
    @Enumerated(EnumType.STRING)
    @Column(name = "term_type", nullable = false, length = 10)
    private LockInFrequencyType termType;

    @Column(name = "effective_from", nullable = false)
    private LocalDate effectiveFrom;

    @Column(name = "effective_to")
    private LocalDate effectiveTo;

    @OneToMany(mappedBy = "chart", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("position ASC")
    private List<DepositRateSlab> slabs = new ArrayList<>();

    public boolean inForceOn(LocalDate date) {
        return !date.isBefore(effectiveFrom) && (effectiveTo == null || !date.isAfter(effectiveTo));
    }

    /** True when this chart and the dates {@code from}–{@code to} (open-ended when null) share at least one day. */
    public boolean overlaps(LocalDate from, LocalDate to) {
        boolean startsBeforeOtherEnds = to == null || !effectiveFrom.isAfter(to);
        boolean otherStartsBeforeThisEnds = effectiveTo == null || !from.isAfter(effectiveTo);
        return startsBeforeOtherEnds && otherStartsBeforeThisEnds;
    }

    /** Replace-all, keeping the given order as the slabs' positions. */
    public void replaceSlabs(List<DepositRateSlab> next) {
        slabs.clear();
        for (int i = 0; i < next.size(); i++) {
            DepositRateSlab slab = next.get(i);
            slab.setChart(this);
            slab.setPosition(i + 1);
            slabs.add(slab);
        }
    }
}
