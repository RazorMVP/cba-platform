package com.cba.charge;


import com.cba.common.time.BankTime;
import com.cba.common.exception.CbaException;
import com.cba.customer.Customer;
import com.cba.accounting.GlAccountRepository;
import com.cba.loan.Loan;
import com.cba.loan.LoanGlPosting;
import com.cba.loan.LoanPaymentSource;
import com.cba.loan.LoanStatus;
import com.cba.loan.LoanRepaymentSchedule;
import com.cba.loan.RepaymentScheduleEngine;
import com.cba.audit.AuditLogService;
import com.cba.product.LoanProduct;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("ChargeService — unit tests")
class ChargeServiceTest {

    @Mock ChargeRepository chargeRepository;
    @Mock LoanChargeRepository loanChargeRepository;
    @Mock com.cba.charge.ChargeCapGuard chargeCapGuard;
    @Mock ClientChargeRepository clientChargeRepository;
    @Mock EntityManager entityManager;
    @Mock LoanGlPosting loanGlPosting;
    @Mock GlAccountRepository glAccountRepository;

    @InjectMocks ChargeService chargeService;

    /** The bank's currency, as FunctionalCurrency.resolve: the request's code, else the record's, else NGN. */
    @Mock com.cba.accounting.FunctionalCurrency functionalCurrency;
    @Mock RepaymentScheduleEngine scheduleEngine;
    @Mock AuditLogService auditLogService;

    @org.junit.jupiter.api.BeforeEach
    void bankCurrencyIsNaira() {
        lenient().when(functionalCurrency.resolve(any(), any())).thenAnswer(inv -> {
            String requested = inv.getArgument(0);
            String current = inv.getArgument(1);
            if (requested != null && !requested.isBlank()) {
                return com.cba.common.money.CurrencyCodes.require(requested, "currencyCode");
            }
            return current != null ? current : "NGN";
        });
    }


    private UUID chargeDefId;
    private UUID loanId;
    private UUID customerId;
    private ChargeDefinition chargeDef;

    @BeforeEach
    void setUp() {
        chargeDefId = UUID.randomUUID();
        loanId = UUID.randomUUID();
        customerId = UUID.randomUUID();

        chargeDef = new ChargeDefinition();
        chargeDef.setId(chargeDefId);
        chargeDef.setName("Processing Fee");
        chargeDef.setCurrencyCode("USD");
        chargeDef.setChargeAppliesTo(ChargeDefinition.ChargeAppliesTo.LOAN);
        chargeDef.setChargeTimeType(ChargeDefinition.ChargeTimeType.DISBURSEMENT);
        chargeDef.setChargeCalculation(ChargeDefinition.ChargeCalculation.FLAT);
        chargeDef.setAmount(new BigDecimal("50.00"));
        chargeDef.setPenalty(false);
        chargeDef.setActive(true);
    }

    @Nested
    @DisplayName("Charge Definitions")
    class ChargeDefinitions {

        @Test
        @DisplayName("listCharges returns all when appliesTo is null")
        void listCharges_noFilter_returnsAll() {
            when(chargeRepository.findAll(any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(chargeDef)));

            Page<ChargeDefinition> result = chargeService.listCharges(null, Pageable.unpaged());
            assertThat(result.getContent()).hasSize(1);
            verify(chargeRepository).findAll(any(Pageable.class));
        }

        @Test
        @DisplayName("listCharges filters by appliesTo when provided")
        void listCharges_withFilter_callsFilteredQuery() {
            when(chargeRepository.findByChargeAppliesTo(eq(ChargeDefinition.ChargeAppliesTo.LOAN), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(chargeDef)));

            Page<ChargeDefinition> result = chargeService.listCharges(
                ChargeDefinition.ChargeAppliesTo.LOAN, Pageable.unpaged());
            assertThat(result.getContent()).hasSize(1);
            verify(chargeRepository).findByChargeAppliesTo(
                eq(ChargeDefinition.ChargeAppliesTo.LOAN), any(Pageable.class));
        }

        @Test
        @DisplayName("getCharge returns charge when found")
        void getCharge_found() {
            when(chargeRepository.findById(chargeDefId)).thenReturn(Optional.of(chargeDef));
            ChargeDefinition result = chargeService.getCharge(chargeDefId);
            assertThat(result.getName()).isEqualTo("Processing Fee");
        }

        @Test
        @DisplayName("getCharge throws when not found")
        void getCharge_notFound_throws() {
            when(chargeRepository.findById(chargeDefId)).thenReturn(Optional.empty());
            assertThatThrownBy(() -> chargeService.getCharge(chargeDefId))
                .isInstanceOf(CbaException.class);
        }

        @Test
        @DisplayName("createCharge saves new charge definition")
        void createCharge_success() {
            when(chargeRepository.save(any())).thenReturn(chargeDef);

            ChargeService.CreateChargeRequest req = new ChargeService.CreateChargeRequest(
                "Processing Fee", "USD",
                ChargeDefinition.ChargeAppliesTo.LOAN,
                ChargeDefinition.ChargeTimeType.DISBURSEMENT,
                ChargeDefinition.ChargeCalculation.FLAT,
                new BigDecimal("50.00"), false, true
            );
            ChargeDefinition result = chargeService.createCharge(req);
            assertThat(result.getName()).isEqualTo("Processing Fee");
            verify(chargeRepository).save(any(ChargeDefinition.class));
        }

        @Test
        @DisplayName("updateCharge updates and saves existing charge")
        void updateCharge_success() {
            when(chargeRepository.findById(chargeDefId)).thenReturn(Optional.of(chargeDef));
            when(chargeRepository.save(any())).thenReturn(chargeDef);

            ChargeService.CreateChargeRequest req = new ChargeService.CreateChargeRequest(
                "Updated Fee", "USD",
                ChargeDefinition.ChargeAppliesTo.LOAN,
                ChargeDefinition.ChargeTimeType.DISBURSEMENT,
                ChargeDefinition.ChargeCalculation.FLAT,
                new BigDecimal("75.00"), false, true
            );
            ChargeDefinition result = chargeService.updateCharge(chargeDefId, req);
            assertThat(result).isNotNull();
            verify(chargeRepository).save(any(ChargeDefinition.class));
        }

        @Test
        @DisplayName("deleteCharge removes charge definition")
        void deleteCharge_success() {
            when(chargeRepository.findById(chargeDefId)).thenReturn(Optional.of(chargeDef));

            assertThatCode(() -> chargeService.deleteCharge(chargeDefId))
                .doesNotThrowAnyException();
            verify(chargeRepository).delete(chargeDef);
        }
    }

    @Nested
    @DisplayName("Loan Charges")
    class LoanCharges {

        private UUID loanChargeId;
        private LoanCharge loanCharge;
        private Loan loan;

        private static final BigDecimal FIFTY = new BigDecimal("50.00");

        @BeforeEach
        void setUpLoanCharge() {
            loanChargeId = UUID.randomUUID();

            LoanProduct product = new LoanProduct();
            product.setCurrencyCode("USD");
            loan = new Loan();
            loan.setId(loanId);
            loan.setProduct(product);
            loan.setStatus(LoanStatus.ACTIVE);

            chargeDef.setChargeTimeType(ChargeDefinition.ChargeTimeType.SPECIFIED_DUE_DATE);
            // L.3: paying, waiving or deleting a charge locks its loan first.
            lenient().when(entityManager.find(Loan.class, loanId, LockModeType.PESSIMISTIC_WRITE)).thenReturn(loan);

            loanCharge = new LoanCharge();
            loanCharge.setId(loanChargeId);
            loanCharge.setLoan(loan);
            loanCharge.setChargeDefinition(chargeDef);
            loanCharge.setName("Processing Fee");
            loanCharge.setCurrencyCode("USD");
            loanCharge.setChargeTimeType(ChargeDefinition.ChargeTimeType.SPECIFIED_DUE_DATE);
            loanCharge.setChargeCalculation(ChargeDefinition.ChargeCalculation.FLAT);
            loanCharge.setAmount(FIFTY);
            loanCharge.setAmountOutstanding(FIFTY);
        }

        private LoanCharge add(BigDecimal amount, LocalDate dueDate) {
            when(entityManager.find(Loan.class, loanId, LockModeType.PESSIMISTIC_WRITE)).thenReturn(loan);
            when(chargeRepository.findById(chargeDefId)).thenReturn(Optional.of(chargeDef));
            return chargeService.addLoanCharge(loanId, new ChargeService.AddChargeRequest(chargeDefId, amount, dueDate));
        }

        @Test
        @DisplayName("getLoanCharges returns page for loan")
        void getLoanCharges_returnsPage() {
            when(loanChargeRepository.findByLoanId(eq(loanId), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(loanCharge)));

            Page<LoanCharge> result = chargeService.getLoanCharges(loanId, Pageable.unpaged());
            assertThat(result.getContent()).hasSize(1);
        }

        @Test
        @DisplayName("a fee due today is income now: DR fees receivable / CR fee income")
        void addLoanCharge_dueToday_recognisesIncome() {
            when(loanChargeRepository.save(any())).thenAnswer(i -> i.getArgument(0));

            LoanCharge result = add(FIFTY, BankTime.today());

            assertThat(result.getIncomeRecognizedOn()).isEqualTo(BankTime.today());
            verify(loanGlPosting).postChargeRecognition(eq(loan), any(LoanCharge.class), eq(FIFTY), eq(BankTime.today()));
        }

        @Test
        @DisplayName("a fee due later is not income yet: nothing posted")
        void addLoanCharge_futureFee_notRecognised() {
            when(loanChargeRepository.save(any())).thenAnswer(i -> i.getArgument(0));

            LoanCharge result = add(FIFTY, BankTime.today().plusDays(10));

            assertThat(result.getIncomeRecognizedOn()).isNull();
            verifyNoInteractions(loanGlPosting);
        }

        @Test
        @DisplayName("a penalty is income when charged, whatever its due date")
        void addLoanCharge_penalty_recognisedNow() {
            chargeDef.setPenalty(true);
            when(loanChargeRepository.save(any())).thenAnswer(i -> i.getArgument(0));

            LoanCharge result = add(FIFTY, BankTime.today().plusDays(10));

            assertThat(result.getIncomeRecognizedOn()).isEqualTo(BankTime.today());
            verify(loanGlPosting).postChargeRecognition(eq(loan), any(LoanCharge.class), eq(FIFTY), any());
        }

        @Test
        @DisplayName("a disbursement fee after disbursement is rejected: it is deducted at disbursement")
        void addLoanCharge_originationFeeAfterDisbursement_rejected() {
            chargeDef.setChargeTimeType(ChargeDefinition.ChargeTimeType.DISBURSEMENT);

            assertThatThrownBy(() -> add(FIFTY, null))
                .isInstanceOf(CbaException.class).hasMessageContaining("before the loan is disbursed");
            verify(loanChargeRepository, never()).save(any());
        }

        @Test
        @DisplayName("a disbursement fee before disbursement is recorded, not income yet")
        void addLoanCharge_originationFeeBeforeDisbursement_recorded() {
            chargeDef.setChargeTimeType(ChargeDefinition.ChargeTimeType.DISBURSEMENT);
            loan.setStatus(LoanStatus.APPROVED);
            when(loanChargeRepository.save(any())).thenAnswer(i -> i.getArgument(0));

            LoanCharge result = add(FIFTY, null);

            assertThat(result.getIncomeRecognizedOn()).isNull();
            verifyNoInteractions(loanGlPosting);
        }

        @Test
        @DisplayName("a penalty on a non-performing loan goes to suspense, not income")
        void addLoanCharge_penaltyOnNonPerformingLoan_suspended() {
            chargeDef.setPenalty(true);
            loan.setNonPerforming(true);
            when(loanChargeRepository.save(any())).thenAnswer(i -> i.getArgument(0));

            LoanCharge result = add(FIFTY, null);

            assertThat(result.isSuspended()).isTrue();
            verify(loanGlPosting).postChargeToSuspense(eq(loan), any(LoanCharge.class), eq(FIFTY), any());
            verify(loanGlPosting, never()).postChargeRecognition(any(), any(), any(), any());
        }

        @Test
        @DisplayName("paying a suspended penalty releases it from suspense to income")
        void payLoanCharge_suspended_releasesSuspense() {
            loanCharge.setIncomeRecognizedOn(BankTime.today());
            loanCharge.setSuspended(true);
            when(loanChargeRepository.findById(loanChargeId)).thenReturn(Optional.of(loanCharge));
            when(loanChargeRepository.save(any())).thenAnswer(i -> i.getArgument(0));

            LoanCharge result = chargeService.payLoanCharge(loanId, loanChargeId, null);

            assertThat(result.isSuspended()).isFalse();
            verify(loanGlPosting).postChargeSuspenseRelease(eq(loan), eq(loanCharge), eq(FIFTY), any());
        }

        @Test
        @DisplayName("waiving a suspended penalty clears it against suspense, never touching income")
        void waiveLoanCharge_suspended_clearsAgainstSuspense() {
            loanCharge.setIncomeRecognizedOn(BankTime.today());
            loanCharge.setSuspended(true);
            when(loanChargeRepository.findById(loanChargeId)).thenReturn(Optional.of(loanCharge));
            when(loanChargeRepository.save(any())).thenAnswer(i -> i.getArgument(0));

            chargeService.waiveLoanCharge(loanId, loanChargeId);

            verify(loanGlPosting).postSuspendedChargeWaiver(eq(loan), eq(loanCharge), eq(FIFTY), any());
            verify(loanGlPosting, never()).postChargeWaiver(any(), any(), any(), any());
        }

        @Test
        @DisplayName("a charge in another currency than the loan is rejected")
        void addLoanCharge_currencyMismatch_rejected() {
            chargeDef.setCurrencyCode("KES");

            assertThatThrownBy(() -> add(FIFTY, null))
                .isInstanceOf(CbaException.class).hasMessageContaining("KES");
        }

        @Test
        @DisplayName("addLoanCharge throws when loan not found")
        void addLoanCharge_loanNotFound_throws() {
            when(entityManager.find(Loan.class, loanId, LockModeType.PESSIMISTIC_WRITE)).thenReturn(null);

            ChargeService.AddChargeRequest req = new ChargeService.AddChargeRequest(chargeDefId, FIFTY, BankTime.today());
            assertThatThrownBy(() -> chargeService.addLoanCharge(loanId, req))
                .isInstanceOf(CbaException.class);
        }

        // ── L.2: percentages calculated, money in whole minor units ──────────

        private void percent(ChargeDefinition.ChargeCalculation calculation, String pct) {
            chargeDef.setChargeCalculation(calculation);
            chargeDef.setAmount(new BigDecimal(pct));
            doAnswer(i -> {
                LoanCharge c = i.getArgument(0);
                c.setId(UUID.randomUUID());
                return c;
            }).when(loanChargeRepository).save(any());
        }

        @Test
        @DisplayName("L.2: a percentage of the loan amount is calculated, HALF_EVEN to the cent (2.125% of 1,000 = 21.25; 1.2345% of 1,200 = 14.81)")
        void percentOfAmount_calculated() {
            loan.setApprovedAmount(new BigDecimal("1200.00"));
            percent(ChargeDefinition.ChargeCalculation.PERCENT_OF_AMOUNT, "1.2345");
            assertThat(add(null, BankTime.today()).getAmount()).isEqualByComparingTo("14.81");
            // 0.0625% of 1,000 = 0.625 → 0.62 (half to even), not 0.63
            loan.setApprovedAmount(new BigDecimal("1000.00"));
            percent(ChargeDefinition.ChargeCalculation.PERCENT_OF_AMOUNT, "0.0625");
            assertThat(add(null, BankTime.today()).getAmount()).isEqualByComparingTo("0.62");
        }

        @Test
        @DisplayName("L.2: a yen loan's percentage charge is whole yen (0 decimal places)")
        void percentOfAmount_yen() {
            loan.getProduct().setCurrencyCode("JPY");
            chargeDef.setCurrencyCode("JPY");
            loan.setApprovedAmount(new BigDecimal("100000"));
            percent(ChargeDefinition.ChargeCalculation.PERCENT_OF_AMOUNT, "1.2345");
            assertThat(add(null, BankTime.today()).getAmount()).isEqualByComparingTo("1234");
        }

        @Test
        @DisplayName("L.2: a percentage of interest adds the schedule's interest; with no schedule it is projected")
        void percentOfInterest() {
            loan.setApprovedAmount(new BigDecimal("1200.00"));
            LoanRepaymentSchedule a = new LoanRepaymentSchedule();
            a.setInterestDue(new BigDecimal("10.00"));
            LoanRepaymentSchedule b = new LoanRepaymentSchedule();
            b.setInterestDue(new BigDecimal("5.55"));
            loan.getRepaymentSchedule().addAll(List.of(a, b));
            percent(ChargeDefinition.ChargeCalculation.PERCENT_OF_AMOUNT_AND_INTEREST, "1");
            assertThat(add(null, BankTime.today()).getAmount()).isEqualByComparingTo("12.16"); // 1% of 1,215.55
            verifyNoInteractions(scheduleEngine);

            loan.getRepaymentSchedule().clear();
            when(scheduleEngine.generateAnnuitySchedule(eq(loan), any(), any(), anyInt(), any())).thenReturn(List.of(a));
            percent(ChargeDefinition.ChargeCalculation.PERCENT_OF_INTEREST, "10");
            assertThat(add(null, BankTime.today()).getAmount()).isEqualByComparingTo("1.00");
        }

        @Test
        @DisplayName("L.2: an amount typed for a percentage charge is refused — it is calculated")
        void percent_typedAmount_refused() {
            loan.setApprovedAmount(new BigDecimal("1200.00"));
            chargeDef.setChargeCalculation(ChargeDefinition.ChargeCalculation.PERCENT_OF_AMOUNT);
            chargeDef.setAmount(new BigDecimal("2.5"));
            assertThatThrownBy(() -> add(new BigDecimal("2.5"), BankTime.today()))
                .isInstanceOf(CbaException.class).hasMessageContaining("2.5% of the loan amount");
            verifyNoInteractions(loanGlPosting);
        }

        @Test
        @DisplayName("L.2: a flat amount with more decimals than the currency is refused")
        void flat_fraction_refused() {
            assertThatThrownBy(() -> add(new BigDecimal("50.005"), BankTime.today()))
                .isInstanceOf(CbaException.class).hasMessageContaining("more decimal places");
            verifyNoInteractions(loanGlPosting);
        }

        @Test
        @DisplayName("paying a recognised charge collects it from the linked account by default")
        void payLoanCharge_success() {
            loanCharge.setIncomeRecognizedOn(BankTime.today());
            when(loanChargeRepository.findById(loanChargeId)).thenReturn(Optional.of(loanCharge));
            when(loanChargeRepository.save(any())).thenAnswer(i -> i.getArgument(0));

            LoanCharge result = chargeService.payLoanCharge(loanId, loanChargeId, null);

            assertThat(result.isPaid()).isTrue();
            assertThat(result.getAmountPaid()).isEqualByComparingTo(FIFTY);
            assertThat(result.getAmountOutstanding()).isEqualByComparingTo(BigDecimal.ZERO);
            verify(loanGlPosting).postChargePayment(eq(loan), eq(loanCharge),
                eq(new LoanPaymentSource(LoanPaymentSource.Method.ACCOUNT, null, null)), eq(FIFTY), any());
        }

        @Test
        @DisplayName("a fee not yet due cannot be paid")
        void payLoanCharge_notDue_throws() {
            when(loanChargeRepository.findById(loanChargeId)).thenReturn(Optional.of(loanCharge));

            assertThatThrownBy(() -> chargeService.payLoanCharge(loanId, loanChargeId, null))
                .isInstanceOf(CbaException.class).hasMessageContaining("cannot be paid before");
            verifyNoInteractions(loanGlPosting);
        }

        @Test
        @DisplayName("a written-off loan's charges can't be paid or waived: receivables are off the books")
        void writtenOffLoan_payAndWaive_throw() {
            loan.setStatus(LoanStatus.WRITTEN_OFF);
            loanCharge.setIncomeRecognizedOn(BankTime.today());
            when(loanChargeRepository.findById(loanChargeId)).thenReturn(Optional.of(loanCharge));

            assertThatThrownBy(() -> chargeService.payLoanCharge(loanId, loanChargeId, null))
                .isInstanceOf(CbaException.class).hasMessageContaining("written off");
            assertThatThrownBy(() -> chargeService.waiveLoanCharge(loanId, loanChargeId))
                .isInstanceOf(CbaException.class).hasMessageContaining("written off");
            verifyNoInteractions(loanGlPosting);
        }

        @Test
        @DisplayName("payLoanCharge throws when charge not found for loan")
        void payLoanCharge_notFound_throws() {
            UUID wrongLoanId = UUID.randomUUID();
            when(entityManager.find(Loan.class, wrongLoanId, LockModeType.PESSIMISTIC_WRITE)).thenReturn(new Loan());
            when(loanChargeRepository.findById(loanChargeId)).thenReturn(Optional.of(loanCharge));

            assertThatThrownBy(() -> chargeService.payLoanCharge(wrongLoanId, loanChargeId, null))
                .isInstanceOf(CbaException.class);
        }

        @Test
        @DisplayName("waiving a recognised charge reverses its income")
        void waiveLoanCharge_recognised_reversesIncome() {
            loanCharge.setIncomeRecognizedOn(BankTime.today());
            when(loanChargeRepository.findById(loanChargeId)).thenReturn(Optional.of(loanCharge));
            when(loanChargeRepository.save(any())).thenAnswer(i -> i.getArgument(0));

            LoanCharge result = chargeService.waiveLoanCharge(loanId, loanChargeId);

            assertThat(result.isWaived()).isTrue();
            assertThat(result.getAmountWaived()).isEqualByComparingTo(FIFTY);
            assertThat(result.getAmountOutstanding()).isEqualByComparingTo(BigDecimal.ZERO);
            verify(loanGlPosting).postChargeWaiver(eq(loan), eq(loanCharge), eq(FIFTY), any());
        }

        @Test
        @DisplayName("waiving a charge that was never income posts nothing")
        void waiveLoanCharge_unrecognised_noPosting() {
            when(loanChargeRepository.findById(loanChargeId)).thenReturn(Optional.of(loanCharge));
            when(loanChargeRepository.save(any())).thenAnswer(i -> i.getArgument(0));

            assertThat(chargeService.waiveLoanCharge(loanId, loanChargeId).isWaived()).isTrue();
            verifyNoInteractions(loanGlPosting);
        }

        @Test
        @DisplayName("deleteLoanCharge removes a charge with nothing posted")
        void deleteLoanCharge_success() {
            when(loanChargeRepository.findById(loanChargeId)).thenReturn(Optional.of(loanCharge));

            assertThatCode(() -> chargeService.deleteLoanCharge(loanId, loanChargeId))
                .doesNotThrowAnyException();
            verify(loanChargeRepository).delete(loanCharge);
        }

        @Test
        @DisplayName("a charge already in the ledger cannot be deleted")
        void deleteLoanCharge_posted_rejected() {
            loanCharge.setIncomeRecognizedOn(BankTime.today());
            when(loanChargeRepository.findById(loanChargeId)).thenReturn(Optional.of(loanCharge));

            assertThatThrownBy(() -> chargeService.deleteLoanCharge(loanId, loanChargeId))
                .isInstanceOf(CbaException.class).hasMessageContaining("waive it instead");
            verify(loanChargeRepository, never()).delete(any());
        }
    }

    @Nested
    @DisplayName("Client Charges")
    class ClientCharges {

        private UUID clientChargeId;
        private ClientCharge clientCharge;
        private Customer customer;

        @BeforeEach
        void setUpClientCharge() {
            clientChargeId = UUID.randomUUID();

            customer = new Customer();
            customer.setId(customerId);

            clientCharge = new ClientCharge();
            clientCharge.setId(clientChargeId);
            clientCharge.setCustomer(customer);
            clientCharge.setChargeDefinition(chargeDef);
            clientCharge.setName("Annual Fee");
            clientCharge.setCurrencyCode("USD");
            clientCharge.setChargeTimeType(ChargeDefinition.ChargeTimeType.ANNUAL_FEE);
            clientCharge.setChargeCalculation(ChargeDefinition.ChargeCalculation.FLAT);
            clientCharge.setAmount(new BigDecimal("25.00"));
            clientCharge.setAmountOutstanding(new BigDecimal("25.00"));
        }

        @Test
        @DisplayName("getClientCharges returns page for customer")
        void getClientCharges_returnsPage() {
            when(clientChargeRepository.findByCustomerId(eq(customerId), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(clientCharge)));

            Page<ClientCharge> result = chargeService.getClientCharges(customerId, Pageable.unpaged());
            assertThat(result.getContent()).hasSize(1);
        }

        @Test
        @DisplayName("addClientCharge creates client charge when customer exists")
        void addClientCharge_success() {
            when(entityManager.find(Customer.class, customerId)).thenReturn(customer);
            when(chargeRepository.findById(chargeDefId)).thenReturn(Optional.of(chargeDef));
            when(clientChargeRepository.save(any())).thenReturn(clientCharge);

            ChargeService.AddChargeRequest req = new ChargeService.AddChargeRequest(
                chargeDefId, new BigDecimal("25.00"), BankTime.today());
            ClientCharge result = chargeService.addClientCharge(customerId, req);
            assertThat(result).isNotNull();
            verify(clientChargeRepository).save(any(ClientCharge.class));
        }

        @Test
        @DisplayName("addClientCharge throws when customer not found")
        void addClientCharge_customerNotFound_throws() {
            when(entityManager.find(Customer.class, customerId)).thenReturn(null);

            ChargeService.AddChargeRequest req = new ChargeService.AddChargeRequest(
                chargeDefId, new BigDecimal("25.00"), BankTime.today());
            assertThatThrownBy(() -> chargeService.addClientCharge(customerId, req))
                .isInstanceOf(CbaException.class);
        }

        @Test
        @DisplayName("waiveClientCharge marks client charge as waived")
        void waiveClientCharge_success() {
            when(clientChargeRepository.findById(clientChargeId)).thenReturn(Optional.of(clientCharge));
            when(clientChargeRepository.save(any())).thenReturn(clientCharge);

            ClientCharge result = chargeService.waiveClientCharge(customerId, clientChargeId);
            assertThat(result.isWaived()).isTrue();
            assertThat(result.getAmountOutstanding()).isEqualByComparingTo(BigDecimal.ZERO);
        }

        @Test
        @DisplayName("waiveClientCharge throws when charge belongs to different customer")
        void waiveClientCharge_wrongCustomer_throws() {
            UUID wrongCustomerId = UUID.randomUUID();
            when(clientChargeRepository.findById(clientChargeId)).thenReturn(Optional.of(clientCharge));

            assertThatThrownBy(() -> chargeService.waiveClientCharge(wrongCustomerId, clientChargeId))
                .isInstanceOf(CbaException.class);
        }
    }
}
