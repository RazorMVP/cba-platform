package com.cba.charge;

import com.cba.accounting.FunctionalCurrency;
import com.cba.common.exception.CbaException;
import com.cba.common.time.BankTime;
import com.cba.loan.Loan;
import com.cba.loan.LoanGlPosting;
import com.cba.loan.LoanRepaymentSchedule;
import com.cba.loan.LoanStatus;
import com.cba.loan.RepaymentScheduleEngine;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Refuses a loan fee above the regulator's cap in force on its date (L.4, decision L4-3: {@code 400
 * CHARGE_EXCEEDS_CAP}). The caps themselves are data ({@link ChargeCapService}); how each one is measured is decision
 * L4-5 of {@code docs/plans/2026-12-23-l4-configurable-fee-caps.md}. A category with no rule in force is not capped.
 * Every amount is compared after HALF_EVEN rounding to the loan currency's minor unit, so a fee exactly at the cap
 * passes.
 */
@Component
@RequiredArgsConstructor
public class ChargeCapGuard {

    private static final Set<LoanStatus> PRE_DISBURSEMENT =
            EnumSet.of(LoanStatus.SUBMITTED, LoanStatus.UNDER_REVIEW, LoanStatus.APPROVED);
    /** A penal charge's month: CBN states the cap "per month"; counted in blocks of 30 days after the grace period. */
    private static final int DAYS_PER_MONTH = 30;

    private final ChargeCapService caps;
    private final FunctionalCurrency functionalCurrency;
    private final LoanChargeRepository loanChargeRepository;

    // ── Categories ───────────────────────────────────────────────────────────────────────────────────────────────

    /** A definition's category: its own, else a penalty is PENAL_CHARGE and a disbursement fee MANAGEMENT_FEE. */
    public static RegulatoryCategory categoryOf(ChargeDefinition def) {
        if (def.getRegulatoryCategory() != null) return def.getRegulatoryCategory();
        return defaultCategory(def.isPenalty(), def.getChargeTimeType());
    }

    static RegulatoryCategory categoryOf(LoanCharge charge) {
        ChargeDefinition def = charge.getChargeDefinition();
        if (def != null && def.getRegulatoryCategory() != null) return def.getRegulatoryCategory();
        return defaultCategory(charge.isPenalty(), charge.getChargeTimeType());
    }

    private static RegulatoryCategory defaultCategory(boolean penalty, ChargeDefinition.ChargeTimeType timeType) {
        if (penalty) return RegulatoryCategory.PENAL_CHARGE;
        if (timeType == ChargeDefinition.ChargeTimeType.DISBURSEMENT) return RegulatoryCategory.MANAGEMENT_FEE;
        return null;
    }

    // ── Checks ───────────────────────────────────────────────────────────────────────────────────────────────────

    /** A new charge of {@code amount} on {@code loan}, dated {@code date}. */
    public void requireWithinCaps(Loan loan, ChargeDefinition def, BigDecimal amount, LocalDate date) {
        String currency = LoanGlPosting.currency(loan);
        ChargeCap.CurrencyScope scope = scopeOf(currency);
        List<LoanCharge> charges = loanChargeRepository.findByLoanIdOrderByCreatedAtAsc(loan.getId());
        RegulatoryCategory category = categoryOf(def);
        if (category == RegulatoryCategory.PENAL_CHARGE) {
            requirePenalWithinCap(loan, charges, amount, currency, scope, date);
            return;
        }
        if (category != null) {
            // Every fee of the category on the loan counts, whatever date it was given — restructuring fees too: the
            // system records no restructuring event to tie a fee to, so a second one waits for that (commit security
            // review: counting "the same date" let a caller repeat the fee under different due dates).
            BigDecimal already = charges.stream()
                    .filter(c -> categoryOf(c) == category)
                    .map(ChargeCapGuard::net).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (category == RegulatoryCategory.MANAGEMENT_FEE) already = already.add(pendingProductFee(loan));
            requireWithin(category, scope, date, base(loan, category), already, amount, currency);
        }
        requireWithin(RegulatoryCategory.TOTAL_LENDING_FEES, scope, date, principal(loan),
                lendingFees(loan, charges), amount, currency);
    }

    /**
     * At disbursement: the product's origination fee and the disbursement charges are both the management fee, and
     * the product's fee may have changed after charges were added — so they are checked together, before any posting.
     */
    public void requireOriginationWithinCaps(Loan loan, LocalDate date) {
        String currency = LoanGlPosting.currency(loan);
        ChargeCap.CurrencyScope scope = scopeOf(currency);
        List<LoanCharge> charges = loanChargeRepository.findByLoanIdOrderByCreatedAtAsc(loan.getId());
        BigDecimal management = charges.stream()
                .filter(c -> categoryOf(c) == RegulatoryCategory.MANAGEMENT_FEE)
                .map(ChargeCapGuard::net).reduce(BigDecimal.ZERO, BigDecimal::add);
        requireWithin(RegulatoryCategory.MANAGEMENT_FEE, scope, date, principal(loan), management,
                pendingProductFee(loan), currency);
        BigDecimal otherFees = charges.stream().filter(c -> !c.isPenalty())
                .map(ChargeCapGuard::net).reduce(BigDecimal.ZERO, BigDecimal::add);
        requireWithin(RegulatoryCategory.TOTAL_LENDING_FEES, scope, date, principal(loan), otherFees,
                pendingProductFee(loan), currency);
    }

    /**
     * A percentage definition of the loan amount whose percentage is above the cap in force today can never be
     * applied within it (every base is at most the loan amount) — refused when it is saved.
     */
    public void requireDefinitionWithinCap(ChargeDefinition def) {
        if (def.getChargeAppliesTo() != ChargeDefinition.ChargeAppliesTo.LOAN
                || def.getChargeCalculation() != ChargeDefinition.ChargeCalculation.PERCENT_OF_AMOUNT
                || def.getAmount() == null) {
            return;
        }
        RegulatoryCategory category = categoryOf(def);
        if (category == RegulatoryCategory.PENAL_CHARGE) return;
        ChargeCap.CurrencyScope scope = scopeOf(def.getCurrencyCode());
        LocalDate today = BankTime.today();
        if (category != null) requirePercentWithin(def, category, scope, today);
        requirePercentWithin(def, RegulatoryCategory.TOTAL_LENDING_FEES, scope, today);
    }

    private void requirePercentWithin(ChargeDefinition def, RegulatoryCategory category,
                                      ChargeCap.CurrencyScope scope, LocalDate date) {
        caps.inForce(category, scope, date).ifPresent(cap -> {
            if (def.getAmount().compareTo(cap.getMaxPercent()) > 0) {
                throw CbaException.badRequest("CHARGE_EXCEEDS_CAP", label(category) + ": "
                        + plain(def.getAmount()) + "% of the loan amount is above the cap of "
                        + plain(cap.getMaxPercent()) + "% (" + cap.getSource() + ")");
            }
        });
    }

    // ── Measures ─────────────────────────────────────────────────────────────────────────────────────────────────

    private void requireWithin(RegulatoryCategory category, ChargeCap.CurrencyScope scope, LocalDate date,
                               BigDecimal base, BigDecimal already, BigDecimal amount, String currency) {
        Optional<ChargeCap> rule = caps.inForce(category, scope, date);
        if (rule.isEmpty()) return;
        ChargeCap cap = rule.get();
        BigDecimal max = RepaymentScheduleEngine.toMinorUnit(base.multiply(cap.getMaxPercent()).movePointLeft(2),
                RepaymentScheduleEngine.minorDigits(currency));
        if (already.add(amount).compareTo(max) > 0) {
            throw CbaException.badRequest("CHARGE_EXCEEDS_CAP", label(category) + ": at most " + money(currency, max)
                    + " (" + plain(cap.getMaxPercent()) + "% of " + money(currency, base) + "; " + cap.getSource()
                    + "). Already charged " + money(currency, already) + "; this charge " + money(currency, amount));
        }
    }

    /**
     * Penal charges: none within the grace period after a due date; after it, at most the rule's per cent of each
     * overdue instalment's unpaid amount for every month (30 days) it has been past the grace period, less the penal
     * charges already made since the oldest of those instalments fell due.
     */
    private void requirePenalWithinCap(Loan loan, List<LoanCharge> charges, BigDecimal amount, String currency,
                                       ChargeCap.CurrencyScope scope, LocalDate date) {
        Optional<ChargeCap> rule = caps.inForce(RegulatoryCategory.PENAL_CHARGE, scope, date);
        if (rule.isEmpty()) return;
        ChargeCap cap = rule.get();
        int grace = cap.getGraceDays() == null ? 0 : cap.getGraceDays();
        BigDecimal base = BigDecimal.ZERO;
        LocalDate oldest = null;
        List<LoanRepaymentSchedule> schedule = loan.getRepaymentSchedule() == null ? List.of() : loan.getRepaymentSchedule();
        for (LoanRepaymentSchedule s : schedule) {
            if (s.getDueDate() == null || !s.getDueDate().isBefore(date) || s.isSettled()) continue;
            long daysPast = ChronoUnit.DAYS.between(s.getDueDate(), date);
            if (daysPast <= grace) continue;
            long months = (daysPast - grace - 1) / DAYS_PER_MONTH + 1;
            base = base.add(s.unpaid().multiply(BigDecimal.valueOf(months)));
            if (oldest == null || s.getDueDate().isBefore(oldest)) oldest = s.getDueDate();
        }
        if (oldest == null) {
            throw CbaException.badRequest("CHARGE_EXCEEDS_CAP", "Penal charge: nothing on this loan has been overdue for"
                    + " more than the " + grace + "-day grace period (" + cap.getSource() + ")");
        }
        LocalDate since = oldest;
        BigDecimal already = charges.stream()
                .filter(c -> categoryOf(c) == RegulatoryCategory.PENAL_CHARGE)
                .filter(c -> !chargedOn(c).isBefore(since))
                .map(ChargeCapGuard::net).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal max = RepaymentScheduleEngine.toMinorUnit(base.multiply(cap.getMaxPercent()).movePointLeft(2),
                RepaymentScheduleEngine.minorDigits(currency));
        if (already.add(amount).compareTo(max) > 0) {
            throw CbaException.badRequest("CHARGE_EXCEEDS_CAP", "Penal charge: at most " + money(currency, max)
                    + " (" + plain(cap.getMaxPercent()) + "% per month of the unpaid amount past the " + grace
                    + "-day grace period; " + cap.getSource() + "). Already charged " + money(currency, already)
                    + " since " + since + "; this charge " + money(currency, amount));
        }
    }

    /** Each category's base (decision L4-5). */
    private static BigDecimal base(Loan loan, RegulatoryCategory category) {
        return switch (category) {
            case MANAGEMENT_FEE, TOTAL_LENDING_FEES -> principal(loan);
            // The undisbursed amount: all of it before disbursement; a disbursed loan has none (no tranches).
            case COMMITMENT_FEE -> PRE_DISBURSEMENT.contains(loan.getStatus()) ? principal(loan) : BigDecimal.ZERO;
            case RESTRUCTURING_FEE -> loan.getOutstandingBalance() == null ? BigDecimal.ZERO : loan.getOutstandingBalance();
            // The additional amount disbursed: the system has no top-ups, so there is none.
            case FACILITY_ENHANCEMENT_FEE -> BigDecimal.ZERO;
            case PENAL_CHARGE -> throw new IllegalStateException("penal charges have their own measure");
        };
    }

    private static BigDecimal principal(Loan loan) {
        return loan.getApprovedAmount() != null ? loan.getApprovedAmount() : loan.getPrincipalAmount();
    }

    /** The product's origination fee is charged at disbursement; before that it isn't among the loan's charges yet. */
    private static BigDecimal pendingProductFee(Loan loan) {
        if (!PRE_DISBURSEMENT.contains(loan.getStatus())) return BigDecimal.ZERO;
        BigDecimal fee = loan.getProduct().getOriginationFee();
        return fee == null ? BigDecimal.ZERO : fee;
    }

    private static BigDecimal lendingFees(Loan loan, List<LoanCharge> charges) {
        return charges.stream().filter(c -> !c.isPenalty())
                .map(ChargeCapGuard::net).reduce(pendingProductFee(loan), BigDecimal::add);
    }

    /** What a charge still asks of the borrower: its amount less anything waived. */
    private static BigDecimal net(LoanCharge c) {
        if (c.isWaived()) return BigDecimal.ZERO;
        BigDecimal waived = c.getAmountWaived() == null ? BigDecimal.ZERO : c.getAmountWaived();
        return c.getAmount().subtract(waived).max(BigDecimal.ZERO);
    }

    /**
     * The bank day a charge was added — the server's own record, never the due date the caller gave (commit security
     * review: a back-dated due date took a penalty out of the count).
     */
    private static LocalDate chargedOn(LoanCharge c) {
        return c.getCreatedAt().atZoneSameInstant(BankTime.zone()).toLocalDate();
    }

    private ChargeCap.CurrencyScope scopeOf(String currency) {
        return functionalCurrency.get().equalsIgnoreCase(currency)
                ? ChargeCap.CurrencyScope.LOCAL : ChargeCap.CurrencyScope.FOREIGN;
    }

    private static String label(RegulatoryCategory category) {
        return switch (category) {
            case MANAGEMENT_FEE -> "Management fee";
            case FACILITY_ENHANCEMENT_FEE -> "Facility enhancement fee";
            case RESTRUCTURING_FEE -> "Restructuring fee";
            case COMMITMENT_FEE -> "Commitment fee";
            case PENAL_CHARGE -> "Penal charge";
            case TOTAL_LENDING_FEES -> "Total lending fees";
        };
    }

    private static String money(String currency, BigDecimal amount) {
        return currency + " " + amount.setScale(RepaymentScheduleEngine.minorDigits(currency),
                java.math.RoundingMode.HALF_EVEN).toPlainString();
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }
}
