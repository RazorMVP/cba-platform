package com.cba.product;

import com.cba.account.term.DepositAccountTermRepository;
import com.cba.account.term.RecurringDeposits;
import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import com.cba.common.time.BankTime;
import com.cba.deposit.AccountApplicationRules;
import com.cba.product.dto.RateChartRequest;
import com.cba.product.dto.RateChartResponse;
import com.cba.product.dto.RateQuoteResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Rate charts for term deposit products (deposit open items R, R1a/R2a — Fineract's model).
 *
 * <p>The rate a deposit books when it opens, and again when it renews, is {@link #rateFor}: the slab of the chart in
 * force on that day that matches its term and amount, or the product's single rate when no chart is in force. A
 * chart in force with no matching slab refuses the deposit ({@code 400 RATE_NOT_AVAILABLE}) rather than falling back
 * to the product's rate — a rate sheet that leaves a band out means the bank hasn't set a rate for it. A booked rate
 * never changes afterwards (IFRS 9 §4.2.1: the contractual rate is fixed at recognition).
 *
 * <p>A chart a deposit booked from is the record of where that rate came from, so it can't be deleted and its bands
 * can't be rewritten; it can be renamed, and ended (not before today, so no booking falls outside its dates).
 */
@Service
@RequiredArgsConstructor
public class RateChartService {

    public static final String SOURCE_CHART = "RATE_CHART";
    public static final String SOURCE_PRODUCT = "PRODUCT";

    private final DepositRateChartRepository chartRepository;
    private final DepositProductRepository productRepository;
    private final DepositAccountTermRepository termRepository;
    private final AuditLogService auditLogService;

    /** A booked rate and the chart it came from (null: the product's rate). */
    public record BookedRate(BigDecimal rate, UUID rateChartId, String rateChartName) {
        public String source() { return rateChartId == null ? SOURCE_PRODUCT : SOURCE_CHART; }
    }

    // ── Reading the rate ─────────────────────────────────────────────────────────────────────────────────────────

    /**
     * The rate a deposit matched on {@code bandAmount}, for {@code period} {@code periodType} starting on
     * {@code start}, books on this product. {@code 400 RATE_NOT_AVAILABLE} when a chart is in force and no slab
     * matches. A term or amount that can't be read gets the product's rate: the term and amount checks refuse it.
     */
    @Transactional(readOnly = true)
    public BookedRate rateFor(DepositProduct product, BigDecimal bandAmount, int period, LockInFrequencyType periodType,
                              LocalDate start) {
        String refusal = refusal(product, bandAmount, period, periodType, start);
        if (refusal != null) throw CbaException.badRequest("RATE_NOT_AVAILABLE", refusal);
        DepositRateChart chart = inForce(product, bandAmount, period, periodType, start);
        if (chart == null) {
            return new BookedRate(product.getInterestRate() == null ? BigDecimal.ZERO : product.getInterestRate(),
                    null, null);
        }
        DepositRateSlab slab = slabFor(chart, bandAmount, period, periodType, start);
        return new BookedRate(slab.getAnnualRate(), chart.getId(), chart.getName());
    }

    /** Why {@link #rateFor} would refuse, or null when there is a rate (renewal falls back to HOLD on a refusal). */
    @Transactional(readOnly = true)
    public String refusal(DepositProduct product, BigDecimal bandAmount, int period, LockInFrequencyType periodType,
                          LocalDate start) {
        DepositRateChart chart = inForce(product, bandAmount, period, periodType, start);
        if (chart == null || slabFor(chart, bandAmount, period, periodType, start) != null) return null;
        return "Rate chart \"" + chart.getName() + "\" has no rate for a term of " + period + " " + periodType
                + " and an amount of " + bandAmount.stripTrailingZeros().toPlainString();
    }

    private DepositRateChart inForce(DepositProduct product, BigDecimal bandAmount, int period,
                                     LockInFrequencyType periodType, LocalDate start) {
        if (period <= 0 || periodType == null || bandAmount == null) return null;
        List<DepositRateChart> charts = chartRepository.findInForce(product.getId(), start);
        return charts.isEmpty() ? null : charts.get(0);
    }

    private static DepositRateSlab slabFor(DepositRateChart chart, BigDecimal bandAmount, int period,
                                           LockInFrequencyType periodType, LocalDate start) {
        LocalDate end = AccountApplicationRules.endOf(start, period, periodType);
        return chart.getSlabs().stream()
                .filter(s -> s.matchesTerm(start, end, chart.getTermType()) && s.matchesAmount(bandAmount))
                .findFirst().orElse(null);
    }

    /**
     * The amount a deposit's bands are matched on: the deposit amount, or for a recurring deposit the instalment
     * times the number of instalments its schedule will have — what the customer commits to save.
     */
    public static BigDecimal bandAmount(DepositProduct product, BigDecimal amount, int period,
                                        LockInFrequencyType periodType, LocalDate start) {
        if (amount == null || product.getAccountType() != DepositAccountType.RECURRING_DEPOSIT
                || product.getRecurringFrequency() == null || product.getRecurringFrequencyType() == null
                || period <= 0 || periodType == null) {
            return amount;
        }
        LocalDate maturity = AccountApplicationRules.endOf(start, period, periodType);
        int count = RecurringDeposits.instalmentCount(start, maturity, product.getRecurringFrequency(),
                product.getRecurringFrequencyType());
        return amount.multiply(BigDecimal.valueOf(count));
    }

    /** {@code GET /deposit-products/{id}/rate} (R2a): what opening such a deposit on {@code date} would book. */
    @Transactional(readOnly = true)
    public RateQuoteResponse quote(UUID productId, BigDecimal amount, int period, LockInFrequencyType periodType,
                                   LocalDate date) {
        DepositProduct product = product(productId);
        if (amount == null || amount.signum() <= 0) {
            throw CbaException.badRequest("INVALID_AMOUNT", "amount must be greater than zero");
        }
        if (period <= 0 || periodType == null) {
            throw CbaException.badRequest("TERM_OUT_OF_RANGE", "period must be greater than zero, with a periodType");
        }
        LocalDate on = date == null ? BankTime.today() : date;
        BigDecimal band = bandAmount(product, amount, period, periodType, on);
        BookedRate rate = rateFor(product, band, period, periodType, on);
        return new RateQuoteResponse(rate.rate(), rate.source(), rate.rateChartId(), rate.rateChartName(), band, on);
    }

    // ── Managing charts ──────────────────────────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<RateChartResponse> list(UUID productId) {
        product(productId);
        return chartRepository.findByProductIdOrderByEffectiveFromDesc(productId).stream()
                .map(c -> RateChartResponse.of(c, termRepository.existsByRateChartId(c.getId())))
                .toList();
    }

    @Transactional
    public RateChartResponse create(UUID productId, RateChartRequest request) {
        requireTermProduct(product(productId));
        List<DepositRateSlab> slabs = slabs(request);
        requireValid(request, slabs);
        requireNoOverlappingChart(productId, null, request.effectiveFrom(), request.effectiveTo());

        DepositRateChart chart = new DepositRateChart();
        chart.setProductId(productId);
        chart.setName(request.name().trim());
        chart.setTermType(request.termType());
        chart.setEffectiveFrom(request.effectiveFrom());
        chart.setEffectiveTo(request.effectiveTo());
        chart.replaceSlabs(slabs);
        DepositRateChart saved = chartRepository.saveAndFlush(chart);
        auditLogService.log("DEPOSIT_RATE_CHART", saved.getId().toString(), "CREATED", null, auditOf(saved));
        return RateChartResponse.of(saved, false);
    }

    @Transactional
    public RateChartResponse update(UUID productId, UUID chartId, RateChartRequest request) {
        requireTermProduct(product(productId));
        DepositRateChart chart = chart(productId, chartId);
        List<DepositRateSlab> slabs = slabs(request);
        requireValid(request, slabs);
        requireNoOverlappingChart(productId, chartId, request.effectiveFrom(), request.effectiveTo());

        boolean inUse = termRepository.existsByRateChartId(chartId);
        if (inUse) {
            boolean bandsChanged = chart.getTermType() != request.termType()
                    || !chart.getEffectiveFrom().equals(request.effectiveFrom())
                    || !sameSlabs(chart.getSlabs(), slabs);
            if (bandsChanged) {
                throw CbaException.conflict("RATE_CHART_IN_USE", "Deposits booked their rate from \"" + chart.getName()
                        + "\": only its name and end date can change. Add a new chart for new rates");
            }
            boolean endChanged = !Objects.equals(chart.getEffectiveTo(), request.effectiveTo());
            if (endChanged && request.effectiveTo() != null && request.effectiveTo().isBefore(BankTime.today())) {
                throw CbaException.conflict("RATE_CHART_IN_USE", "Deposits booked their rate from \"" + chart.getName()
                        + "\": it can end today at the earliest");
            }
        }
        AuditValues before = auditOf(chart);
        chart.setName(request.name().trim());
        chart.setTermType(request.termType());
        chart.setEffectiveFrom(request.effectiveFrom());
        chart.setEffectiveTo(request.effectiveTo());
        if (!inUse) chart.replaceSlabs(slabs);
        DepositRateChart saved = chartRepository.saveAndFlush(chart);
        auditLogService.log("DEPOSIT_RATE_CHART", chartId.toString(), "UPDATED", before, auditOf(saved));
        return RateChartResponse.of(saved, inUse);
    }

    @Transactional
    public void delete(UUID productId, UUID chartId) {
        DepositRateChart chart = chart(productId, chartId);
        if (termRepository.existsByRateChartId(chartId)) {
            throw CbaException.conflict("RATE_CHART_IN_USE", "Deposits booked their rate from \"" + chart.getName()
                    + "\": it can't be deleted. Give it an end date instead");
        }
        AuditValues before = auditOf(chart);
        chartRepository.delete(chart);
        auditLogService.log("DEPOSIT_RATE_CHART", chartId.toString(), "DELETED", before, null);
    }

    // ── Rules ────────────────────────────────────────────────────────────────────────────────────────────────────

    private static void requireTermProduct(DepositProduct product) {
        if (product.getAccountType() != DepositAccountType.FIXED_DEPOSIT
                && product.getAccountType() != DepositAccountType.RECURRING_DEPOSIT) {
            throw CbaException.badRequest("RATE_CHART_NOT_ALLOWED",
                    "Rate charts are for fixed and recurring deposit products, not " + product.getAccountType());
        }
    }

    private static List<DepositRateSlab> slabs(RateChartRequest request) {
        List<DepositRateSlab> slabs = new ArrayList<>();
        for (RateChartRequest.Slab s : request.slabs()) {
            slabs.add(new DepositRateSlab(s.termOver(), s.termUpTo(), s.amountOver(), s.amountUpTo(), s.annualRate()));
        }
        return slabs;
    }

    static void requireValid(RateChartRequest request, List<DepositRateSlab> slabs) {
        if (request.effectiveTo() != null && request.effectiveTo().isBefore(request.effectiveFrom())) {
            throw CbaException.badRequest("INVALID_DATES", "effectiveTo can't be before effectiveFrom");
        }
        for (int i = 0; i < slabs.size(); i++) {
            DepositRateSlab s = slabs.get(i);
            if (s.getTermUpTo() != null && s.getTermUpTo() <= s.getTermOver()) {
                throw CbaException.badRequest("INVALID_RATE_SLAB",
                        "Slab " + (i + 1) + ": the term must go up to more than " + s.getTermOver());
            }
            BigDecimal low = s.getAmountOver() == null ? BigDecimal.ZERO : s.getAmountOver();
            if (s.getAmountUpTo() != null && s.getAmountUpTo().compareTo(low) <= 0) {
                throw CbaException.badRequest("INVALID_RATE_SLAB", "Slab " + (i + 1)
                        + ": the amount must go up to more than " + low.stripTrailingZeros().toPlainString());
            }
        }
        for (int i = 0; i < slabs.size(); i++) {
            for (int j = i + 1; j < slabs.size(); j++) {
                if (slabs.get(i).overlaps(slabs.get(j))) {
                    throw CbaException.badRequest("OVERLAPPING_SLABS", "Slabs " + (i + 1) + " and " + (j + 1)
                            + " cover some of the same terms and amounts, so a deposit could get either rate");
                }
            }
        }
    }

    private void requireNoOverlappingChart(UUID productId, UUID self, LocalDate from, LocalDate to) {
        for (DepositRateChart other : chartRepository.findByProductIdOrderByEffectiveFromDesc(productId)) {
            if (!other.getId().equals(self) && other.overlaps(from, to)) {
                throw CbaException.badRequest("OVERLAPPING_CHARTS", "Rate chart \"" + other.getName()
                        + "\" is in force on some of the same days (from " + other.getEffectiveFrom()
                        + (other.getEffectiveTo() == null ? ", no end" : " to " + other.getEffectiveTo())
                        + "): give it an end date first");
            }
        }
    }

    private static boolean sameSlabs(List<DepositRateSlab> a, List<DepositRateSlab> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (!a.get(i).sameAs(b.get(i))) return false;
        }
        return true;
    }

    private DepositProduct product(UUID productId) {
        return productRepository.findById(productId)
                .orElseThrow(() -> CbaException.notFound("DepositProduct", productId));
    }

    private DepositRateChart chart(UUID productId, UUID chartId) {
        return chartRepository.findByIdAndProductId(chartId, productId)
                .orElseThrow(() -> CbaException.notFound("RateChart", chartId));
    }

    private static AuditValues auditOf(DepositRateChart c) {
        List<AuditValues> slabs = c.getSlabs().stream()
                .map(s -> AuditValues.of("termOver", s.getTermOver(), "termUpTo", s.getTermUpTo(),
                        "amountOver", s.getAmountOver(), "amountUpTo", s.getAmountUpTo(),
                        "annualRate", s.getAnnualRate()))
                .toList();
        return AuditValues.of("productId", c.getProductId(), "name", c.getName(), "termType", c.getTermType(),
                "effectiveFrom", c.getEffectiveFrom(), "effectiveTo", c.getEffectiveTo(), "slabs", slabs);
    }
}
