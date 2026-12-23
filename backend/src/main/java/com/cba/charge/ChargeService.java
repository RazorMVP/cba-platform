package com.cba.charge;


import com.cba.common.time.BankTime;
import com.cba.common.exception.CbaException;
import com.cba.customer.Customer;
import com.cba.accounting.GlAccount;
import com.cba.accounting.GlAccountRepository;
import com.cba.loan.Loan;
import com.cba.loan.LoanGlPosting;
import com.cba.loan.LoanPaymentSource;
import com.cba.loan.LoanStatus;
import com.cba.loan.LoanRepaymentSchedule;
import com.cba.loan.RepaymentScheduleEngine;
import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ChargeService {

    private final ChargeRepository chargeRepository;
    private final LoanChargeRepository loanChargeRepository;
    private final ClientChargeRepository clientChargeRepository;
    private final EntityManager entityManager;
    private final LoanGlPosting loanGlPosting;
    private final GlAccountRepository glAccountRepository;
    private final com.cba.accounting.FunctionalCurrency functionalCurrency;
    private final RepaymentScheduleEngine scheduleEngine;
    private final AuditLogService auditLogService;
    private final ChargeCapGuard chargeCapGuard;

    /**
     * {@code incomeAccountId}: optional INCOME GL account for this charge's revenue. {@code regulatoryCategory}: the
     * kind of regulated loan fee, for the caps (L.4; LOAN charges only, never TOTAL_LENDING_FEES).
     */
    public record CreateChargeRequest(
        String name,
        String currencyCode,
        ChargeDefinition.ChargeAppliesTo chargeAppliesTo,
        ChargeDefinition.ChargeTimeType chargeTimeType,
        ChargeDefinition.ChargeCalculation chargeCalculation,
        java.math.BigDecimal amount,
        boolean penalty,
        boolean active,
        UUID incomeAccountId,
        RegulatoryCategory regulatoryCategory
    ) {
        public CreateChargeRequest(String name, String currencyCode, ChargeDefinition.ChargeAppliesTo chargeAppliesTo,
                                   ChargeDefinition.ChargeTimeType chargeTimeType,
                                   ChargeDefinition.ChargeCalculation chargeCalculation,
                                   java.math.BigDecimal amount, boolean penalty, boolean active) {
            this(name, currencyCode, chargeAppliesTo, chargeTimeType, chargeCalculation, amount, penalty, active, null,
                null);
        }

        public CreateChargeRequest(String name, String currencyCode, ChargeDefinition.ChargeAppliesTo chargeAppliesTo,
                                   ChargeDefinition.ChargeTimeType chargeTimeType,
                                   ChargeDefinition.ChargeCalculation chargeCalculation,
                                   java.math.BigDecimal amount, boolean penalty, boolean active, UUID incomeAccountId) {
            this(name, currencyCode, chargeAppliesTo, chargeTimeType, chargeCalculation, amount, penalty, active,
                incomeAccountId, null);
        }
    }

    public record AddChargeRequest(UUID chargeDefinitionId, java.math.BigDecimal amount, java.time.LocalDate dueDate) {}

    @Transactional(readOnly = true)
    public Page<ChargeDefinition> listCharges(ChargeDefinition.ChargeAppliesTo appliesTo, Pageable pageable) {
        if (appliesTo == null) {
            return chargeRepository.findAll(pageable);
        }
        return chargeRepository.findByChargeAppliesTo(appliesTo, pageable);
    }

    @Transactional(readOnly = true)
    public ChargeDefinition getCharge(UUID id) {
        return chargeRepository.findById(id)
            .orElseThrow(() -> CbaException.notFound("ChargeDefinition", id.toString()));
    }

    @Transactional
    public ChargeDefinition createCharge(CreateChargeRequest req) {
        ChargeDefinition charge = new ChargeDefinition();
        charge.setName(req.name());
        charge.setCurrencyCode(functionalCurrency.resolve(req.currencyCode(), charge.getCurrencyCode()));
        charge.setChargeAppliesTo(req.chargeAppliesTo());
        charge.setChargeTimeType(req.chargeTimeType());
        charge.setChargeCalculation(req.chargeCalculation());
        charge.setAmount(req.amount());
        charge.setPenalty(req.penalty());
        charge.setActive(req.active());
        charge.setIncomeAccountId(validIncomeAccount(req.incomeAccountId()));
        charge.setRegulatoryCategory(validCategory(req));
        requireWholeFlatAmount(charge);
        chargeCapGuard.requireDefinitionWithinCap(charge);
        return chargeRepository.save(charge);
    }

    /**
     * A FLAT charge's amount is money, so a whole minor unit of its currency (L.2, {@code 400 INVALID_AMOUNT}); a
     * percentage charge's amount is the percentage and keeps its decimals.
     */
    private static void requireWholeFlatAmount(ChargeDefinition charge) {
        if (charge.getChargeCalculation() == ChargeDefinition.ChargeCalculation.FLAT) {
            RepaymentScheduleEngine.requireWhole(charge.getAmount(), charge.getCurrencyCode(), "Charge amount");
        } else {
            RepaymentScheduleEngine.requireSane(charge.getAmount(), "Charge percentage");
        }
    }

    /** A regulatory category is for loan charges, and TOTAL_LENDING_FEES is a cap, not a charge's kind (L.4). */
    private static RegulatoryCategory validCategory(CreateChargeRequest req) {
        RegulatoryCategory category = req.regulatoryCategory();
        if (category == null) return null;
        if (req.chargeAppliesTo() != ChargeDefinition.ChargeAppliesTo.LOAN) {
            throw CbaException.badRequest("CATEGORY_ONLY_FOR_LOAN_CHARGES",
                "A regulatory category is for loan charges, not " + req.chargeAppliesTo() + " charges");
        }
        if (category == RegulatoryCategory.TOTAL_LENDING_FEES) {
            throw CbaException.badRequest("INVALID_CATEGORY",
                "TOTAL_LENDING_FEES is the cap on all lending fees together, not a kind of charge");
        }
        if ((category == RegulatoryCategory.PENAL_CHARGE) != req.penalty()) {
            throw CbaException.badRequest("INVALID_CATEGORY",
                "A penalty is a PENAL_CHARGE, and a PENAL_CHARGE is a penalty");
        }
        return category;
    }

    /** A charge's own income account must be an enabled INCOME detail account. */
    private UUID validIncomeAccount(UUID id) {
        if (id == null) return null;
        GlAccount gl = glAccountRepository.findById(id)
            .orElseThrow(() -> CbaException.notFound("GlAccount", id.toString()));
        if (gl.getAccountType() != GlAccount.AccountType.INCOME || gl.getUsage() != GlAccount.Usage.DETAIL
                || gl.isDisabled()) {
            throw CbaException.badRequest("INVALID_INCOME_ACCOUNT",
                "GL " + gl.getGlCode() + " must be an enabled INCOME detail account");
        }
        return id;
    }

    @Transactional
    public ChargeDefinition updateCharge(UUID id, CreateChargeRequest req) {
        ChargeDefinition charge = getCharge(id);
        charge.setName(req.name());
        charge.setCurrencyCode(functionalCurrency.resolve(req.currencyCode(), charge.getCurrencyCode()));
        charge.setChargeAppliesTo(req.chargeAppliesTo());
        charge.setChargeTimeType(req.chargeTimeType());
        charge.setChargeCalculation(req.chargeCalculation());
        charge.setAmount(req.amount());
        charge.setPenalty(req.penalty());
        charge.setActive(req.active());
        charge.setIncomeAccountId(validIncomeAccount(req.incomeAccountId()));
        charge.setRegulatoryCategory(validCategory(req));
        requireWholeFlatAmount(charge);
        chargeCapGuard.requireDefinitionWithinCap(charge);
        return chargeRepository.save(charge);
    }

    @Transactional
    public void deleteCharge(UUID id) {
        ChargeDefinition charge = getCharge(id);
        chargeRepository.delete(charge);
    }

    @Transactional(readOnly = true)
    public Page<LoanCharge> getLoanCharges(UUID loanId, Pageable pageable) {
        return loanChargeRepository.findByLoanId(loanId, pageable);
    }

    /**
     * Applies a charge to a loan. A penalty is income when charged; a fee when due
     * (IFRS 15 §31). A charge that is income now is posted at once (DR fees receivable /
     * CR fee or penalty income); a fee due later stays unrecognised until its due date.
     */
    @Transactional
    public LoanCharge addLoanCharge(UUID loanId, AddChargeRequest req) {
        // L.3: the loan row-locked first, like every path that moves money on a loan.
        Loan loan = entityManager.find(Loan.class, loanId, LockModeType.PESSIMISTIC_WRITE);
        if (loan == null) throw CbaException.notFound("Loan", loanId.toString());
        if (!OPEN_LOAN.contains(loan.getStatus()) && !PRE_DISBURSEMENT.contains(loan.getStatus())) {
            throw CbaException.badRequest("LOAN_NOT_OPEN", "Charges cannot be added to a " + loan.getStatus() + " loan");
        }
        ChargeDefinition def = getCharge(req.chargeDefinitionId());
        if (def.getChargeTimeType() == ChargeDefinition.ChargeTimeType.DISBURSEMENT
                && !PRE_DISBURSEMENT.contains(loan.getStatus())) {
            // An origination fee is deducted from the proceeds at disbursement and spread
            // through the effective interest rate (IFRS 9 B5.4.2); afterwards it is too late.
            throw CbaException.badRequest("ORIGINATION_FEE_AFTER_DISBURSEMENT",
                "Disbursement charges can only be added before the loan is disbursed");
        }
        String loanCurrency = LoanGlPosting.currency(loan);
        if (!loanCurrency.equalsIgnoreCase(def.getCurrencyCode())) {
            throw CbaException.badRequest("CHARGE_CURRENCY_MISMATCH",
                "Charge " + def.getName() + " is in " + def.getCurrencyCode() + "; the loan is in " + loanCurrency);
        }
        // L.2: a percentage charge is the percentage of its base, calculated here — until L.2 it took whatever was
        // typed, and the web typed the percentage itself (a 2.5 % fee booked as 2.50). Money is a whole minor unit.
        BigDecimal amount;
        Calculation calculation = null;
        if (def.getChargeCalculation() != ChargeDefinition.ChargeCalculation.FLAT) {
            if (req.amount() != null) {
                throw CbaException.badRequest("CHARGE_AMOUNT_CALCULATED", def.getName() + " is "
                    + percentText(def) + "% of " + baseText(def.getChargeCalculation()) + "; it is calculated, not typed");
            }
            calculation = calculate(def, loan, loanCurrency);
            amount = calculation.amount();
        } else {
            amount = req.amount() != null ? req.amount() : def.getAmount();
            RepaymentScheduleEngine.requireWhole(amount, loanCurrency, "Charge amount");
        }
        if (amount == null || amount.signum() <= 0) {
            throw CbaException.badRequest("CHARGE_AMOUNT_REQUIRED", "A positive charge amount is required");
        }
        // L.4: within the regulator's cap in force on the charge's date. A fee due later is charged then; a penalty is
        // recognised the day it is added, so it is always checked today (commit security review: a future due date
        // let a penalty be measured against months that hadn't passed).
        LocalDate capDate = !def.isPenalty() && req.dueDate() != null && req.dueDate().isAfter(BankTime.today())
            ? req.dueDate() : BankTime.today();
        chargeCapGuard.requireWithinCaps(loan, def, amount, capDate);

        LoanCharge lc = new LoanCharge();
        lc.setLoan(loan);
        lc.setChargeDefinition(def);
        lc.setName(def.getName());
        lc.setCurrencyCode(def.getCurrencyCode());
        lc.setChargeTimeType(def.getChargeTimeType());
        lc.setChargeCalculation(def.getChargeCalculation());
        lc.setAmount(amount);
        lc.setAmountOutstanding(amount);
        lc.setPenalty(def.isPenalty());
        lc.setDueForCollectionAsOfDate(req.dueDate());

        LocalDate today = BankTime.today();
        boolean incomeNow = OPEN_LOAN.contains(loan.getStatus())
            && (lc.isPenalty() || req.dueDate() == null || !req.dueDate().isAfter(today));
        if (incomeNow) {
            if (loan.isNonPerforming() && lc.isPenalty()) {
                // Non-performing loan: the penalty is held in suspense, not income (CBN).
                loanGlPosting.postChargeToSuspense(loan, lc, amount, today);
                lc.setSuspended(true);
            } else {
                loanGlPosting.postChargeRecognition(loan, lc, amount, today);
            }
            lc.setIncomeRecognizedOn(today);
        }
        LoanCharge saved = loanChargeRepository.save(lc);
        if (calculation != null) {
            auditLogService.log("LOAN_CHARGE", saved.getId().toString(), "CALCULATED", (AuditValues) null, AuditValues.of(
                "loanId", loanId, "chargeDefinitionId", def.getId(), "calculation", def.getChargeCalculation().name(),
                "percentage", def.getAmount(), "base", calculation.base(), "amount", amount));
        }
        return saved;
    }

    /** A percentage charge: its base and the amount, HALF_EVEN to the loan currency's minor unit. */
    record Calculation(BigDecimal base, BigDecimal amount) {}

    /**
     * The base of a percentage charge (Fineract's charge calculation types): the loan amount (approved, else applied
     * for); the contract's scheduled interest — projected on the same terms as disbursement uses until the loan has a
     * schedule; or both.
     */
    Calculation calculate(ChargeDefinition def, Loan loan, String currency) {
        BigDecimal percent = def.getAmount();
        if (percent == null || percent.signum() <= 0) {
            throw CbaException.badRequest("CHARGE_AMOUNT_REQUIRED", "Charge " + def.getName() + " has no percentage");
        }
        BigDecimal principal = loan.getApprovedAmount() != null ? loan.getApprovedAmount() : loan.getPrincipalAmount();
        BigDecimal base = switch (def.getChargeCalculation()) {
            case PERCENT_OF_AMOUNT -> principal;
            case PERCENT_OF_INTEREST -> scheduledInterest(loan, principal);
            case PERCENT_OF_AMOUNT_AND_INTEREST -> principal.add(scheduledInterest(loan, principal));
            case FLAT -> throw new IllegalStateException("a FLAT charge has no base");
        };
        BigDecimal amount = RepaymentScheduleEngine.toMinorUnit(base.multiply(percent).movePointLeft(2),
            RepaymentScheduleEngine.minorDigits(currency));
        return new Calculation(base, amount);
    }

    private BigDecimal scheduledInterest(Loan loan, BigDecimal principal) {
        List<LoanRepaymentSchedule> schedule = loan.getRepaymentSchedule();
        if (schedule == null || schedule.isEmpty()) {
            schedule = scheduleEngine.generateAnnuitySchedule(loan, principal, loan.getInterestRate(),
                loan.getTermMonths(), BankTime.today().plusMonths(1));
        }
        return schedule.stream().map(LoanRepaymentSchedule::getInterestDue).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static String percentText(ChargeDefinition def) {
        return def.getAmount() == null ? "a percentage" : def.getAmount().stripTrailingZeros().toPlainString();
    }

    private static String baseText(ChargeDefinition.ChargeCalculation calculation) {
        return switch (calculation) {
            case PERCENT_OF_AMOUNT -> "the loan amount";
            case PERCENT_OF_INTEREST -> "the loan's interest";
            case PERCENT_OF_AMOUNT_AND_INTEREST -> "the loan amount and interest";
            case FLAT -> "nothing";
        };
    }

    /** What pays a loan charge: the borrower's account (default) or teller cash. */
    public record PayChargeRequest(String paymentMethod, UUID sourceAccountId, UUID tellerSessionId) {}

    /** Collects the outstanding amount: DR the money source / CR fees receivable. */
    @Transactional
    public LoanCharge payLoanCharge(UUID loanId, UUID chargeId, PayChargeRequest req) {
        LoanCharge lc = findLoanCharge(loanId, chargeId);
        requireNotWrittenOff(lc);
        if (lc.isPaid() || lc.isWaived() || lc.getAmountOutstanding().signum() <= 0) {
            throw CbaException.badRequest("CHARGE_SETTLED", "Charge " + lc.getName() + " has nothing outstanding");
        }
        if (lc.getIncomeRecognizedOn() == null) {
            throw CbaException.badRequest("CHARGE_NOT_DUE",
                "Charge " + lc.getName() + " is due on " + lc.getDueForCollectionAsOfDate() + " and cannot be paid before");
        }
        PayChargeRequest r = req != null ? req : new PayChargeRequest(null, null, null);
        LoanPaymentSource source = LoanPaymentSource.of(r.paymentMethod(), r.sourceAccountId(), r.tellerSessionId());
        BigDecimal amount = lc.getAmountOutstanding();
        loanGlPosting.postChargePayment(lc.getLoan(), lc, source, amount, BankTime.today());
        if (lc.isSuspended()) {
            // Received in cash: a suspended penalty becomes income now (CBN cash basis).
            loanGlPosting.postChargeSuspenseRelease(lc.getLoan(), lc, amount, BankTime.today());
            lc.setSuspended(false);
        }
        lc.setAmountPaid(lc.getAmountPaid().add(amount));
        lc.setAmountOutstanding(BigDecimal.ZERO);
        lc.setPaid(true);
        return loanChargeRepository.save(lc);
    }

    /**
     * Waives what is still outstanding. Income already recognised is reversed (IFRS 15
     * §87-88: the bank gives up consideration it had recognised); a charge not yet income
     * just stops.
     */
    @Transactional
    public LoanCharge waiveLoanCharge(UUID loanId, UUID chargeId) {
        LoanCharge lc = findLoanCharge(loanId, chargeId);
        requireNotWrittenOff(lc);
        BigDecimal outstanding = lc.getAmountOutstanding();
        if (lc.isPaid() || lc.isWaived() || outstanding.signum() <= 0) {
            throw CbaException.badRequest("CHARGE_SETTLED", "Charge " + lc.getName() + " has nothing outstanding to waive");
        }
        if (lc.isSuspended()) {
            // Never income: the waiver just clears the receivable against suspense.
            loanGlPosting.postSuspendedChargeWaiver(lc.getLoan(), lc, outstanding, BankTime.today());
            lc.setSuspended(false);
        } else if (lc.getIncomeRecognizedOn() != null) {
            loanGlPosting.postChargeWaiver(lc.getLoan(), lc, outstanding, BankTime.today());
        }
        lc.setWaived(true);
        lc.setAmountWaived(lc.getAmountWaived().add(outstanding));
        lc.setAmountOutstanding(BigDecimal.ZERO);
        return loanChargeRepository.save(lc);
    }

    /**
     * A written-off loan's receivables are off the books (IFRS 9 §5.4.4): its charges can't
     * be paid or waived. Cash collected goes through a repayment, as a recovery.
     */
    private static void requireNotWrittenOff(LoanCharge lc) {
        if (lc.getLoan() != null && lc.getLoan().getStatus() == LoanStatus.WRITTEN_OFF) {
            throw CbaException.badRequest("LOAN_WRITTEN_OFF",
                    "Loan " + lc.getLoan().getLoanAccountNumber() + " is written off: record cash as a repayment (recovery)");
        }
    }

    /** Only a charge with nothing posted can be deleted; otherwise waive it. */
    @Transactional
    public void deleteLoanCharge(UUID loanId, UUID chargeId) {
        LoanCharge lc = findLoanCharge(loanId, chargeId);
        if (lc.getIncomeRecognizedOn() != null || lc.getAmountPaid().signum() > 0) {
            throw CbaException.badRequest("CHARGE_HAS_POSTINGS",
                "Charge " + lc.getName() + " is already in the ledger; waive it instead of deleting it");
        }
        loanChargeRepository.delete(lc);
    }

    /** The loan's charge — its loan row-locked first (L.3): paying, waiving or deleting a charge moves money on the loan. */
    private LoanCharge findLoanCharge(UUID loanId, UUID chargeId) {
        if (entityManager.find(Loan.class, loanId, LockModeType.PESSIMISTIC_WRITE) == null) {
            throw CbaException.notFound("Loan", loanId.toString());
        }
        return loanChargeRepository.findById(chargeId)
            .filter(c -> c.getLoan().getId().equals(loanId))
            .orElseThrow(() -> CbaException.notFound("LoanCharge", chargeId.toString()));
    }

    private static final Set<LoanStatus> OPEN_LOAN = EnumSet.of(LoanStatus.ACTIVE, LoanStatus.IN_ARREARS);
    private static final Set<LoanStatus> PRE_DISBURSEMENT =
        EnumSet.of(LoanStatus.SUBMITTED, LoanStatus.UNDER_REVIEW, LoanStatus.APPROVED);

    @Transactional(readOnly = true)
    public Page<ClientCharge> getClientCharges(UUID customerId, Pageable pageable) {
        return clientChargeRepository.findByCustomerId(customerId, pageable);
    }

    @Transactional
    public ClientCharge addClientCharge(UUID customerId, AddChargeRequest req) {
        Customer customer = entityManager.find(Customer.class, customerId);
        if (customer == null) throw CbaException.notFound("Customer", customerId.toString());
        ChargeDefinition def = getCharge(req.chargeDefinitionId());
        BigDecimal amount = req.amount() != null ? req.amount()
            : def.getChargeCalculation() == ChargeDefinition.ChargeCalculation.FLAT ? def.getAmount() : null;
        if (amount == null || amount.signum() <= 0) {
            throw CbaException.badRequest("CHARGE_AMOUNT_REQUIRED", "A positive charge amount is required");
        }
        RepaymentScheduleEngine.requireWhole(amount, def.getCurrencyCode(), "Charge amount");
        ClientCharge cc = new ClientCharge();
        cc.setCustomer(customer);
        cc.setChargeDefinition(def);
        cc.setName(def.getName());
        cc.setCurrencyCode(def.getCurrencyCode());
        cc.setChargeTimeType(def.getChargeTimeType());
        cc.setChargeCalculation(def.getChargeCalculation());
        cc.setAmount(amount);
        cc.setAmountOutstanding(amount);
        cc.setPenalty(def.isPenalty());
        cc.setDueDate(req.dueDate());
        return clientChargeRepository.save(cc);
    }

    @Transactional
    public ClientCharge waiveClientCharge(UUID customerId, UUID chargeId) {
        ClientCharge cc = clientChargeRepository.findById(chargeId)
            .filter(c -> c.getCustomer().getId().equals(customerId))
            .orElseThrow(() -> CbaException.notFound("ClientCharge", chargeId.toString()));
        cc.setWaived(true);
        cc.setAmountWaived(cc.getAmount());
        cc.setAmountOutstanding(BigDecimal.ZERO);
        return clientChargeRepository.save(cc);
    }
}
