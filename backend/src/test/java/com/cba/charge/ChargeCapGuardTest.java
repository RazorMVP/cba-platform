package com.cba.charge;

import com.cba.accounting.FunctionalCurrency;
import com.cba.common.exception.CbaException;
import com.cba.loan.Loan;
import com.cba.loan.LoanRepaymentSchedule;
import com.cba.loan.LoanStatus;
import com.cba.product.LoanProduct;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/** L.4: how each loan-fee cap is measured (decision L4-5). The rules come from a mocked {@link ChargeCapService}. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ChargeCapGuardTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 23);

    @Mock ChargeCapService caps;
    @Mock FunctionalCurrency functionalCurrency;
    @Mock LoanChargeRepository loanChargeRepository;

    ChargeCapGuard guard;
    Loan loan;
    List<LoanCharge> charges;

    @BeforeEach
    void setUp() {
        guard = new ChargeCapGuard(caps, functionalCurrency, loanChargeRepository);
        when(functionalCurrency.get()).thenReturn("NGN");
        when(caps.inForce(any(), any(), any())).thenReturn(Optional.empty());
        rule(RegulatoryCategory.MANAGEMENT_FEE, ChargeCap.CurrencyScope.ANY, "1", null);
        rule(RegulatoryCategory.TOTAL_LENDING_FEES, ChargeCap.CurrencyScope.ANY, "2", null);
        rule(RegulatoryCategory.COMMITMENT_FEE, ChargeCap.CurrencyScope.ANY, "1", null);
        rule(RegulatoryCategory.RESTRUCTURING_FEE, ChargeCap.CurrencyScope.ANY, "0.5", null);
        rule(RegulatoryCategory.FACILITY_ENHANCEMENT_FEE, ChargeCap.CurrencyScope.ANY, "1", null);
        rule(RegulatoryCategory.PENAL_CHARGE, ChargeCap.CurrencyScope.LOCAL, "1", 7);
        rule(RegulatoryCategory.PENAL_CHARGE, ChargeCap.CurrencyScope.FOREIGN, "0.25", 7);

        LoanProduct product = new LoanProduct();
        product.setCurrencyCode("NGN");
        product.setOriginationFee(BigDecimal.ZERO);
        loan = new Loan();
        loan.setId(UUID.randomUUID());
        loan.setProduct(product);
        loan.setPrincipalAmount(new BigDecimal("100000.00"));
        loan.setApprovedAmount(new BigDecimal("100000.00"));
        loan.setStatus(LoanStatus.APPROVED);
        charges = new ArrayList<>();
        when(loanChargeRepository.findByLoanIdOrderByCreatedAtAsc(any())).thenReturn(charges);
    }

    @Test
    @DisplayName("management fee: exactly 1 % passes, one kobo more is refused; the product's pending fee counts")
    void managementFee() {
        ChargeDefinition fee = definition(ChargeDefinition.ChargeTimeType.DISBURSEMENT, false, null);
        assertThatCode(() -> guard.requireWithinCaps(loan, fee, new BigDecimal("1000.00"), TODAY)).doesNotThrowAnyException();
        assertRefused(() -> guard.requireWithinCaps(loan, fee, new BigDecimal("1000.01"), TODAY), "Management fee");

        loan.getProduct().setOriginationFee(new BigDecimal("400.00"));
        assertRefused(() -> guard.requireWithinCaps(loan, fee, new BigDecimal("600.01"), TODAY), "Already charged NGN 400.00");
        assertThatCode(() -> guard.requireWithinCaps(loan, fee, new BigDecimal("600.00"), TODAY)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("total lending fees: fees each within their own cap but above 2 % together are refused; waived ones don't count")
    void totalLendingFees() {
        charges.add(charge(ChargeDefinition.ChargeTimeType.DISBURSEMENT, false, "1000.00", TODAY));
        charges.add(charge(ChargeDefinition.ChargeTimeType.SPECIFIED_DUE_DATE, false, "800.00", TODAY));
        ChargeDefinition commitment = definition(ChargeDefinition.ChargeTimeType.SPECIFIED_DUE_DATE, false,
                RegulatoryCategory.COMMITMENT_FEE);
        assertRefused(() -> guard.requireWithinCaps(loan, commitment, new BigDecimal("200.01"), TODAY), "Total lending fees");
        assertThatCode(() -> guard.requireWithinCaps(loan, commitment, new BigDecimal("200.00"), TODAY)).doesNotThrowAnyException();

        charges.get(1).setWaived(true);
        assertThatCode(() -> guard.requireWithinCaps(loan, commitment, new BigDecimal("1000.00"), TODAY)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("commitment fee has no base after disbursement; a facility enhancement fee never has one (no top-ups)")
    void bases() {
        ChargeDefinition commitment = definition(ChargeDefinition.ChargeTimeType.SPECIFIED_DUE_DATE, false,
                RegulatoryCategory.COMMITMENT_FEE);
        loan.setStatus(LoanStatus.ACTIVE);
        assertRefused(() -> guard.requireWithinCaps(loan, commitment, new BigDecimal("0.01"), TODAY), "Commitment fee");

        ChargeDefinition enhancement = definition(ChargeDefinition.ChargeTimeType.SPECIFIED_DUE_DATE, false,
                RegulatoryCategory.FACILITY_ENHANCEMENT_FEE);
        assertRefused(() -> guard.requireWithinCaps(loan, enhancement, new BigDecimal("0.01"), TODAY), "Facility enhancement fee");
    }

    @Test
    @DisplayName("restructuring fee: 0.5 % of the outstanding principal, counting every restructuring fee on the loan whatever its due date")
    void restructuringFee() {
        loan.setStatus(LoanStatus.ACTIVE);
        loan.setOutstandingBalance(new BigDecimal("60000.00"));
        ChargeDefinition restructuring = definition(ChargeDefinition.ChargeTimeType.SPECIFIED_DUE_DATE, false,
                RegulatoryCategory.RESTRUCTURING_FEE);
        assertThatCode(() -> guard.requireWithinCaps(loan, restructuring, new BigDecimal("300.00"), TODAY)).doesNotThrowAnyException();
        assertRefused(() -> guard.requireWithinCaps(loan, restructuring, new BigDecimal("300.01"), TODAY), "Restructuring fee");

        LoanCharge earlier = charge(ChargeDefinition.ChargeTimeType.SPECIFIED_DUE_DATE, false, "300.00", TODAY);
        earlier.setChargeDefinition(restructuring);
        earlier.setDueForCollectionAsOfDate(TODAY.plusDays(40));
        charges.add(earlier);
        assertRefused(() -> guard.requireWithinCaps(loan, restructuring, new BigDecimal("0.01"), TODAY), "Already charged NGN 300.00");
    }

    @Test
    @DisplayName("a penalty given a due date before the overdue instalment still counts: penalties are counted by the day they were added")
    void penalCountsByChargedDay() {
        loan.setStatus(LoanStatus.IN_ARREARS);
        loan.getRepaymentSchedule().add(instalment(TODAY.minusDays(8), "10000.00"));
        LoanCharge backDated = charge(ChargeDefinition.ChargeTimeType.SPECIFIED_DUE_DATE, true, "100.00", TODAY);
        backDated.setDueForCollectionAsOfDate(TODAY.minusYears(1));
        charges.add(backDated);
        ChargeDefinition penalty = definition(ChargeDefinition.ChargeTimeType.SPECIFIED_DUE_DATE, true, null);
        assertRefused(() -> guard.requireWithinCaps(loan, penalty, new BigDecimal("0.01"), TODAY), "Already charged NGN 100.00");
    }

    @Test
    @DisplayName("penal: none within the 7-day grace period; then 1 % per month of the unpaid amount, less penalties already charged")
    void penal() {
        loan.setStatus(LoanStatus.IN_ARREARS);
        loan.getRepaymentSchedule().add(instalment(TODAY.minusDays(5), "10000.00"));
        ChargeDefinition penalty = definition(ChargeDefinition.ChargeTimeType.SPECIFIED_DUE_DATE, true, null);
        assertRefused(() -> guard.requireWithinCaps(loan, penalty, new BigDecimal("1.00"), TODAY), "grace period");

        loan.getRepaymentSchedule().clear();
        loan.getRepaymentSchedule().add(instalment(TODAY.minusDays(8), "10000.00"));
        assertThatCode(() -> guard.requireWithinCaps(loan, penalty, new BigDecimal("100.00"), TODAY)).doesNotThrowAnyException();
        assertRefused(() -> guard.requireWithinCaps(loan, penalty, new BigDecimal("100.01"), TODAY), "Penal charge");

        // 38 days past due = the second month after the grace period: twice the base.
        loan.getRepaymentSchedule().clear();
        loan.getRepaymentSchedule().add(instalment(TODAY.minusDays(38), "10000.00"));
        charges.add(charge(ChargeDefinition.ChargeTimeType.SPECIFIED_DUE_DATE, true, "100.00", TODAY.minusDays(20)));
        assertThatCode(() -> guard.requireWithinCaps(loan, penalty, new BigDecimal("100.00"), TODAY)).doesNotThrowAnyException();
        assertRefused(() -> guard.requireWithinCaps(loan, penalty, new BigDecimal("100.01"), TODAY), "Already charged NGN 100.00");
    }

    @Test
    @DisplayName("a foreign-currency loan's penal charge uses the FOREIGN rule (0.25 %)")
    void foreignPenal() {
        loan.getProduct().setCurrencyCode("USD");
        loan.setStatus(LoanStatus.IN_ARREARS);
        loan.getRepaymentSchedule().add(instalment(TODAY.minusDays(10), "1000.00"));
        ChargeDefinition penalty = definition(ChargeDefinition.ChargeTimeType.SPECIFIED_DUE_DATE, true, null);
        assertThatCode(() -> guard.requireWithinCaps(loan, penalty, new BigDecimal("2.50"), TODAY)).doesNotThrowAnyException();
        assertRefused(() -> guard.requireWithinCaps(loan, penalty, new BigDecimal("2.51"), TODAY), "0.25%");
    }

    @Test
    @DisplayName("no rule in force: not capped")
    void noRule() {
        when(caps.inForce(eq(RegulatoryCategory.MANAGEMENT_FEE), any(), any())).thenReturn(Optional.empty());
        when(caps.inForce(eq(RegulatoryCategory.TOTAL_LENDING_FEES), any(), any())).thenReturn(Optional.empty());
        ChargeDefinition fee = definition(ChargeDefinition.ChargeTimeType.DISBURSEMENT, false, null);
        assertThatCode(() -> guard.requireWithinCaps(loan, fee, new BigDecimal("5000.00"), TODAY)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("a percentage-of-amount definition above the cap is refused when saved; FLAT and penalties are checked when applied")
    void definitions() {
        ChargeDefinition fee = definition(ChargeDefinition.ChargeTimeType.DISBURSEMENT, false, null);
        fee.setChargeCalculation(ChargeDefinition.ChargeCalculation.PERCENT_OF_AMOUNT);
        fee.setAmount(new BigDecimal("1.5"));
        assertRefused(() -> guard.requireDefinitionWithinCap(fee), "1.5% of the loan amount");
        fee.setAmount(new BigDecimal("1"));
        assertThatCode(() -> guard.requireDefinitionWithinCap(fee)).doesNotThrowAnyException();

        ChargeDefinition other = definition(ChargeDefinition.ChargeTimeType.SPECIFIED_DUE_DATE, false, null);
        other.setChargeCalculation(ChargeDefinition.ChargeCalculation.PERCENT_OF_AMOUNT);
        other.setAmount(new BigDecimal("2.5"));
        assertRefused(() -> guard.requireDefinitionWithinCap(other), "Total lending fees");

        ChargeDefinition flat = definition(ChargeDefinition.ChargeTimeType.DISBURSEMENT, false, null);
        flat.setAmount(new BigDecimal("99999.00"));
        assertThatCode(() -> guard.requireDefinitionWithinCap(flat)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("default categories: a penalty is PENAL_CHARGE, a disbursement fee MANAGEMENT_FEE, anything else none")
    void defaults() {
        assertThat(ChargeCapGuard.categoryOf(definition(ChargeDefinition.ChargeTimeType.SPECIFIED_DUE_DATE, true, null)))
                .isEqualTo(RegulatoryCategory.PENAL_CHARGE);
        assertThat(ChargeCapGuard.categoryOf(definition(ChargeDefinition.ChargeTimeType.DISBURSEMENT, false, null)))
                .isEqualTo(RegulatoryCategory.MANAGEMENT_FEE);
        assertThat(ChargeCapGuard.categoryOf(definition(ChargeDefinition.ChargeTimeType.INSTALLMENT_FEE, false, null))).isNull();
        assertThat(ChargeCapGuard.categoryOf(definition(ChargeDefinition.ChargeTimeType.SPECIFIED_DUE_DATE, false,
                RegulatoryCategory.COMMITMENT_FEE))).isEqualTo(RegulatoryCategory.COMMITMENT_FEE);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    void rule(RegulatoryCategory category, ChargeCap.CurrencyScope scope, String percent, Integer grace) {
        ChargeCap cap = new ChargeCap();
        cap.setCategory(category);
        cap.setCurrencyScope(scope);
        cap.setMaxPercent(new BigDecimal(percent));
        cap.setGraceDays(grace);
        cap.setEffectiveFrom(LocalDate.of(2020, 1, 1));
        cap.setSource("test rule " + category);
        if (scope == ChargeCap.CurrencyScope.ANY) {
            when(caps.inForce(eq(category), any(), any())).thenReturn(Optional.of(cap));
        } else {
            when(caps.inForce(eq(category), eq(scope), any())).thenReturn(Optional.of(cap));
        }
    }

    static ChargeDefinition definition(ChargeDefinition.ChargeTimeType timeType, boolean penalty, RegulatoryCategory category) {
        ChargeDefinition def = new ChargeDefinition();
        def.setName("test");
        def.setCurrencyCode("NGN");
        def.setChargeAppliesTo(ChargeDefinition.ChargeAppliesTo.LOAN);
        def.setChargeTimeType(timeType);
        def.setChargeCalculation(ChargeDefinition.ChargeCalculation.FLAT);
        def.setPenalty(penalty);
        def.setRegulatoryCategory(category);
        return def;
    }

    static LoanCharge charge(ChargeDefinition.ChargeTimeType timeType, boolean penalty, String amount, LocalDate date) {
        LoanCharge c = new LoanCharge();
        c.setChargeTimeType(timeType);
        c.setPenalty(penalty);
        c.setAmount(new BigDecimal(amount));
        c.setCreatedAt(date.atStartOfDay().atOffset(ZoneOffset.ofHours(1)).plusHours(12));
        return c;
    }

    static LoanRepaymentSchedule instalment(LocalDate due, String principal) {
        LoanRepaymentSchedule s = new LoanRepaymentSchedule();
        s.setDueDate(due);
        s.setPrincipalDue(new BigDecimal(principal));
        s.setInterestDue(BigDecimal.ZERO);
        return s;
    }

    static void assertRefused(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String text) {
        assertThatThrownBy(call).isInstanceOf(CbaException.class)
                .hasMessageContaining(text)
                .satisfies(e -> assertThat(((CbaException) e).getErrorCode()).isEqualTo("CHARGE_EXCEEDS_CAP"));
    }
}
