package com.cba.product;

import com.cba.loan.RepaymentScheduleEngine;
import com.cba.accounting.GlAccount;
import com.cba.accounting.GlAccountRepository;
import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.charge.ChargeDefinition;
import com.cba.charge.ChargeDefinitionRepository;
import com.cba.common.exception.CbaException;
import com.cba.product.dto.*;
import com.cba.system.Fund;
import com.cba.system.FundRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ProductService {

    private final LoanProductRepository loanProductRepository;
    private final DepositProductRepository depositProductRepository;
    private final GlAccountRepository glAccountRepository;
    private final ChargeDefinitionRepository chargeDefinitionRepository;
    private final FundRepository fundRepository;
    private final AuditLogService auditLogService;
    private final com.cba.accounting.FunctionalCurrency functionalCurrency;
    private final com.cba.account.AccountRepository accountRepository;
    private final com.cba.loan.LoanRepository loanRepository;

    // ── Loan Products ────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<LoanProductResponse> getAllLoanProducts(boolean activeOnly) {
        List<LoanProduct> products = activeOnly
                ? loanProductRepository.findByActiveTrue()
                : loanProductRepository.findAll();
        return products.stream().map(LoanProductResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public LoanProductResponse getLoanProduct(UUID id) {
        return LoanProductResponse.from(findLoanProductById(id));
    }

    @Transactional
    public LoanProductResponse createLoanProduct(LoanProductRequest request) {
        validateLoanProductRanges(request);
        LoanProduct product = new LoanProduct();
        applyLoanProductFields(product, request);
        requireWholeFees(product);
        LoanProduct saved = loanProductRepository.save(product);
        auditLogService.log("LoanProduct", saved.getId().toString(), "CREATE", null, auditOf(saved));
        return LoanProductResponse.from(saved);
    }

    @Transactional
    public LoanProductResponse updateLoanProduct(UUID id, LoanProductRequest request) {
        validateLoanProductRanges(request);
        LoanProduct product = findLoanProductById(id);
        applyLoanProductFields(product, request);
        requireWholeFees(product);
        LoanProduct saved = loanProductRepository.save(product);
        auditLogService.log("LoanProduct", id.toString(), "UPDATE", null, auditOf(saved));
        return LoanProductResponse.from(saved);
    }

    /**
     * L.2: the origination fee is deducted from the proceeds and the late payment fee charged to the borrower — money,
     * so whole minor units of the product's currency ({@code 400 INVALID_AMOUNT}).
     */
    private static void requireWholeFees(LoanProduct product) {
        RepaymentScheduleEngine.requireWhole(product.getOriginationFee(), product.getCurrencyCode(), "Origination fee");
        RepaymentScheduleEngine.requireWhole(product.getLatePaymentFee(), product.getCurrencyCode(), "Late payment fee");
    }

    @Transactional
    public void deactivateLoanProduct(UUID id) {
        LoanProduct product = findLoanProductById(id);
        product.setActive(false);
        loanProductRepository.save(product);
        auditLogService.log("LoanProduct", id.toString(), "DEACTIVATE");
    }

    // ── Deposit Products ─────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<DepositProductResponse> getAllDepositProducts(boolean activeOnly) {
        List<DepositProduct> products = activeOnly
                ? depositProductRepository.findByActiveTrue()
                : depositProductRepository.findAll();
        return products.stream().map(DepositProductResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public DepositProductResponse getDepositProduct(UUID id) {
        return DepositProductResponse.from(findDepositProductById(id));
    }

    @Transactional
    public DepositProductResponse createDepositProduct(DepositProductRequest request) {
        DepositProduct product = new DepositProduct();
        applyDepositProductFields(product, request);
        DepositProduct saved = depositProductRepository.save(product);
        auditLogService.log("DepositProduct", saved.getId().toString(), "CREATE", null, auditOf(saved));
        return DepositProductResponse.from(saved);
    }

    @Transactional
    public DepositProductResponse updateDepositProduct(UUID id, DepositProductRequest request) {
        DepositProduct product = findDepositProductById(id);
        applyDepositProductFields(product, request);
        DepositProduct saved = depositProductRepository.save(product);
        auditLogService.log("DepositProduct", id.toString(), "UPDATE", null, auditOf(saved));
        return DepositProductResponse.from(saved);
    }

    @Transactional
    public void deactivateDepositProduct(UUID id) {
        DepositProduct product = findDepositProductById(id);
        product.setActive(false);
        depositProductRepository.save(product);
        auditLogService.log("DepositProduct", id.toString(), "DEACTIVATE");
    }

    // ── Private helpers ──────────────────────────────────────────────

    private LoanProduct findLoanProductById(UUID id) {
        return loanProductRepository.findById(id)
                .orElseThrow(() -> CbaException.notFound("LoanProduct", id));
    }

    private DepositProduct findDepositProductById(UUID id) {
        return depositProductRepository.findById(id)
                .orElseThrow(() -> CbaException.notFound("DepositProduct", id));
    }

    private void applyLoanProductFields(LoanProduct p, LoanProductRequest r) {
        p.setName(r.name());
        p.setShortName(r.shortName().toUpperCase(Locale.ROOT));
        p.setDescription(r.description());
        String currency = functionalCurrency.resolve(r.currencyCode(), p.getCurrencyCode());
        com.cba.common.money.CurrencyCodes.requireUnchangedWhenInUse(p.getCurrencyCode(), currency,
                p.getId() != null && loanRepository.existsByProductId(p.getId()), "Loan product " + p.getName());
        p.setCurrencyCode(currency);

        // Fund linkage
        p.setFund(r.fundId() != null ? requireFund(r.fundId()) : null);

        // Principal
        p.setMinPrincipal(r.minPrincipal());
        p.setMaxPrincipal(r.maxPrincipal());
        p.setDefaultPrincipal(r.defaultPrincipal());
        p.setInstallmentAmountInMultiplesOf(r.installmentAmountInMultiplesOf());

        // Interest rates
        p.setMinInterestRate(r.minInterestRate());
        p.setMaxInterestRate(r.maxInterestRate());
        p.setDefaultInterestRate(r.defaultInterestRate());
        if (r.interestRateFrequencyType() != null) p.setInterestRateFrequencyType(r.interestRateFrequencyType());
        if (r.interestType() != null)               p.setInterestType(r.interestType());
        if (r.amortizationType() != null)           p.setAmortizationType(r.amortizationType());
        if (r.interestCalculationPeriodType() != null) p.setInterestCalculationPeriodType(r.interestCalculationPeriodType());
        if (r.daysInYearType() != null)             p.setDaysInYearType(r.daysInYearType());
        if (r.daysInMonthType() != null)            p.setDaysInMonthType(r.daysInMonthType());

        // Repayment schedule
        p.setMinTermMonths(r.minTermMonths());
        p.setMaxTermMonths(r.maxTermMonths());
        if (r.numberOfRepayments() != null) p.setNumberOfRepayments(r.numberOfRepayments());
        if (r.repaymentEvery() != null)     p.setRepaymentEvery(r.repaymentEvery());
        if (r.repaymentFrequencyType() != null) p.setRepaymentFrequencyType(r.repaymentFrequencyType());
        if (r.repaymentType() != null)      p.setRepaymentType(r.repaymentType());

        // Grace periods
        p.setGraceOnPrincipalPayment(r.graceOnPrincipalPayment());
        p.setGraceOnInterestPayment(r.graceOnInterestPayment());
        p.setGraceOnInterestCharged(r.graceOnInterestCharged());
        p.setGraceOnArrearsAgeing(r.graceOnArrearsAgeing());
        p.setInArrearsTolerance(r.inArrearsTolerance());

        // Fees
        p.setOriginationFee(r.originationFee() != null ? r.originationFee() : BigDecimal.ZERO);
        p.setLatePaymentFee(r.latePaymentFee() != null ? r.latePaymentFee() : BigDecimal.ZERO);
        if (r.lgdPercentage() != null) p.setLgdPercentage(r.lgdPercentage());

        // Attribute overrides
        if (r.allowAttributeOverrides() != null) {
            AllowAttributeOverrides o = p.getAllowAttributeOverrides() != null
                    ? p.getAllowAttributeOverrides() : new AllowAttributeOverrides();
            var req = r.allowAttributeOverrides();
            if (req.amortizationType() != null)                   o.setAmortizationType(req.amortizationType());
            if (req.interestType() != null)                        o.setInterestType(req.interestType());
            if (req.repaymentEvery() != null)                      o.setRepaymentEvery(req.repaymentEvery());
            if (req.repaymentFrequency() != null)                  o.setRepaymentFrequency(req.repaymentFrequency());
            if (req.repaymentStrategy() != null)                   o.setRepaymentStrategy(req.repaymentStrategy());
            if (req.graceOnPrincipalAndInterestPayment() != null)  o.setGraceOnPrincipalAndInterestPayment(req.graceOnPrincipalAndInterestPayment());
            if (req.graceOnInterestCharged() != null)              o.setGraceOnInterestCharged(req.graceOnInterestCharged());
            if (req.interestRatePerPeriod() != null)               o.setInterestRatePerPeriod(req.interestRatePerPeriod());
            p.setAllowAttributeOverrides(o);
        }

        // GL accounts
        p.setFundSourceAccount(resolveGl(r.fundSourceAccountId()));
        p.setLoanPortfolioAccount(resolveGl(r.loanPortfolioAccountId()));
        p.setTransfersInSuspenseAccount(resolveGl(r.transfersInSuspenseAccountId()));
        p.setInterestOnLoanAccount(resolveGl(r.interestOnLoanAccountId()));
        p.setIncomeFromFeesAccount(resolveGl(r.incomeFromFeesAccountId()));
        p.setIncomeFromPenaltiesAccount(resolveGl(r.incomeFromPenaltiesAccountId()));
        p.setWriteOffAccount(resolveGl(r.writeOffAccountId()));
        p.setOverpaymentLiabilityAccount(resolveGl(r.overpaymentLiabilityAccountId()));

        // Charges (replace-all)
        p.getCharges().clear();
        if (r.chargeIds() != null && !r.chargeIds().isEmpty()) {
            List<ChargeDefinition> charges = chargeDefinitionRepository.findAllById(r.chargeIds());
            p.getCharges().addAll(charges);
        }
    }

    /**
     * A FIXED_DEPOSIT product's term rules: the range a deposit's term and amount must fall in, and the rate reduction
     * on pre-closure. Other products have none — sending them is refused rather than stored and ignored.
     */
    private static void applyDepositTerm(DepositProduct p, DepositProductRequest r) {
        boolean anyTermField = r.minDepositTerm() != null || r.maxDepositTerm() != null
                || r.minDepositAmount() != null || r.maxDepositAmount() != null || r.preClosureRateReduction() != null;
        boolean recurring = r.accountType() == DepositAccountType.RECURRING_DEPOSIT;
        applyInterestPayouts(p, r);
        applyInstalmentReminder(p, r);
        boolean anyFrequencyField = r.recurringFrequency() != null || r.recurringFrequencyType() != null;
        if (!recurring && anyFrequencyField) {
            throw CbaException.badRequest("FREQUENCY_ONLY_FOR_RECURRING_DEPOSIT",
                    "recurringFrequency applies to RECURRING_DEPOSIT products only");
        }
        if (r.accountType() != DepositAccountType.FIXED_DEPOSIT && !recurring) {
            if (anyTermField) {
                throw CbaException.badRequest("TERM_ONLY_FOR_FIXED_DEPOSIT",
                        "Deposit terms, amounts and pre-closure rates apply to FIXED_DEPOSIT and RECURRING_DEPOSIT products only");
            }
            p.setMinDepositTerm(null); p.setMinDepositTermType(null);
            p.setMaxDepositTerm(null); p.setMaxDepositTermType(null);
            p.setMinDepositAmount(null); p.setMaxDepositAmount(null);
            p.setPreClosureRateReduction(null);
            p.setRecurringFrequency(null); p.setRecurringFrequencyType(null);
            return;
        }
        if (recurring) {
            // Instalments fall due every N days, weeks or months; a yearly instalment is a fixed deposit renewed.
            if (r.recurringFrequency() == null || r.recurringFrequencyType() == null
                    || r.recurringFrequencyType() == LockInFrequencyType.YEARS) {
                throw CbaException.badRequest("RECURRING_FREQUENCY_REQUIRED",
                        "A RECURRING_DEPOSIT product needs recurringFrequency and recurringFrequencyType (DAYS, WEEKS or MONTHS)");
            }
        }
        p.setRecurringFrequency(recurring ? r.recurringFrequency() : null);
        p.setRecurringFrequencyType(recurring ? r.recurringFrequencyType() : null);
        requireTermType(r.minDepositTerm(), r.minDepositTermType(), "minDepositTerm");
        requireTermType(r.maxDepositTerm(), r.maxDepositTermType(), "maxDepositTerm");
        if (r.minDepositTerm() != null && r.maxDepositTerm() != null) {
            java.time.LocalDate from = com.cba.common.time.BankTime.today();
            if (com.cba.deposit.AccountApplicationRules.endOf(from, r.minDepositTerm(), r.minDepositTermType())
                    .isAfter(com.cba.deposit.AccountApplicationRules.endOf(from, r.maxDepositTerm(), r.maxDepositTermType()))) {
                throw CbaException.badRequest("INVALID_TERM_RANGE", "minDepositTerm is longer than maxDepositTerm");
            }
        }
        if (r.minDepositAmount() != null && r.maxDepositAmount() != null
                && r.minDepositAmount().compareTo(r.maxDepositAmount()) > 0) {
            throw CbaException.badRequest("INVALID_AMOUNT_RANGE", "minDepositAmount is above maxDepositAmount");
        }
        p.setMinDepositTerm(r.minDepositTerm());
        p.setMinDepositTermType(r.minDepositTerm() != null ? r.minDepositTermType() : null);
        p.setMaxDepositTerm(r.maxDepositTerm());
        p.setMaxDepositTermType(r.maxDepositTerm() != null ? r.maxDepositTermType() : null);
        p.setMinDepositAmount(r.minDepositAmount());
        p.setMaxDepositAmount(r.maxDepositAmount());
        p.setPreClosureRateReduction(r.preClosureRateReduction());
    }

    /**
     * The interest payouts a deposit on the product may choose (deposit open items P1a). Periodic payouts are for
     * FIXED_DEPOSIT products only: a recurring deposit is still being paid in. Left out of the request, the product
     * keeps what it offers — a client that doesn't know the field must not take the choices away (the trap 3d hit
     * with term rules); a product that stops being a fixed deposit offers AT_MATURITY only.
     */
    private static void applyInterestPayouts(DepositProduct p, DepositProductRequest r) {
        java.util.List<InterestPayoutFrequency> requested = r.allowedInterestPayouts();
        boolean fixed = r.accountType() == DepositAccountType.FIXED_DEPOSIT;
        if (requested != null && !fixed && requested.stream().anyMatch(InterestPayoutFrequency::isPeriodic)) {
            throw CbaException.badRequest("PAYOUT_ONLY_FOR_FIXED_DEPOSIT",
                    "Monthly and quarterly interest payouts apply to FIXED_DEPOSIT products only");
        }
        if (!fixed) {
            p.setAllowedInterestPayouts(null);
        } else if (requested != null) {
            p.setAllowedInterestPayouts(requested);
        }
    }

    /**
     * How many days ahead a recurring deposit's customers are reminded of an instalment (deposit open items N1a).
     * 1–30 sets it, 0 turns reminders off, left out keeps what the product has (a client that doesn't know the field
     * must not switch reminders off); a product that isn't a recurring deposit has none.
     */
    private static void applyInstalmentReminder(DepositProduct p, DepositProductRequest r) {
        Integer days = r.instalmentReminderDays();
        boolean recurring = r.accountType() == DepositAccountType.RECURRING_DEPOSIT;
        if (!recurring) {
            if (days != null && days > 0) {
                throw CbaException.badRequest("REMINDER_ONLY_FOR_RECURRING_DEPOSIT",
                        "Instalment reminders apply to RECURRING_DEPOSIT products only");
            }
            p.setInstalmentReminderDays(null);
        } else if (days != null) {
            p.setInstalmentReminderDays(days == 0 ? null : days);
        }
    }

    private static void requireTermType(Integer term, LockInFrequencyType type, String field) {
        if (term != null && type == null) {
            throw CbaException.badRequest("INVALID_TERM_RANGE", field + " needs " + field + "Type (DAYS, WEEKS, MONTHS or YEARS)");
        }
    }

    private void applyDepositProductFields(DepositProduct p, DepositProductRequest r) {
        p.setName(r.name());
        p.setShortName(r.shortName().toUpperCase(Locale.ROOT));
        p.setDescription(r.description());
        p.setAccountType(r.accountType());
        String currency = functionalCurrency.resolve(r.currencyCode(), p.getCurrencyCode());
        com.cba.common.money.CurrencyCodes.requireUnchangedWhenInUse(p.getCurrencyCode(), currency,
                p.getId() != null && accountRepository.existsByProductId(p.getId()), "Deposit product " + p.getName());
        p.setCurrencyCode(currency);

        // Balance
        p.setMinimumBalance(r.minimumBalance() != null ? r.minimumBalance() : BigDecimal.ZERO);
        p.setMinRequiredOpeningBalance(r.minRequiredOpeningBalance());

        // Interest
        p.setInterestRate(r.interestRate() != null ? r.interestRate() : BigDecimal.ZERO);
        if (r.interestCompounding() != null)         p.setInterestCompounding(r.interestCompounding());
        if (r.interestPostingPeriodType() != null)   p.setInterestPostingPeriodType(r.interestPostingPeriodType());
        if (r.daysInYearType() != null)              p.setDaysInYearType(r.daysInYearType());
        if (r.daysInMonthType() != null)             p.setDaysInMonthType(r.daysInMonthType());

        // Lock-in
        p.setLockinPeriodFrequency(r.lockinPeriodFrequency());
        p.setLockinPeriodFrequencyType(r.lockinPeriodFrequencyType());

        // Term (FIXED_DEPOSIT products, PR 3a)
        applyDepositTerm(p, r);

        // Withdrawal
        if (r.withdrawalFeeForTransfers() != null) p.setWithdrawalFeeForTransfers(r.withdrawalFeeForTransfers());

        // Overdraft
        if (r.allowOverdraft() != null) p.setAllowOverdraft(r.allowOverdraft());
        p.setOverdraftLimit(r.overdraftLimit());
        p.setNominalAnnualInterestRateOverdraft(r.nominalAnnualInterestRateOverdraft());
        p.setMinOverdraftForInterestCalculation(r.minOverdraftForInterestCalculation());

        // Accounting
        if (r.accountingType() != null) p.setAccountingType(r.accountingType());

        // GL accounts
        p.setSavingsReferenceAccount(resolveGl(r.savingsReferenceAccountId()));
        p.setSavingsControlAccount(resolveGl(r.savingsControlAccountId()));
        p.setTransfersInSuspenseAccount(resolveGl(r.transfersInSuspenseAccountId()));
        p.setInterestOnSavingsAccount(resolveGl(r.interestOnSavingsAccountId()));
        p.setIncomeFromFeesAccount(resolveGl(r.incomeFromFeesAccountId()));
        p.setIncomeFromPenaltiesAccount(resolveGl(r.incomeFromPenaltiesAccountId()));
        p.setWriteOffAccount(resolveGl(r.writeOffAccountId()));
        p.setOverdraftPortfolioControlAccount(resolveGl(r.overdraftPortfolioControlAccountId()));

        // Charges (replace-all)
        p.getCharges().clear();
        if (r.chargeIds() != null && !r.chargeIds().isEmpty()) {
            List<ChargeDefinition> charges = chargeDefinitionRepository.findAllById(r.chargeIds());
            p.getCharges().addAll(charges);
        }
    }

    private void validateLoanProductRanges(LoanProductRequest r) {
        if (r.minPrincipal().compareTo(r.maxPrincipal()) > 0)
            throw CbaException.badRequest("INVALID_RANGE", "minPrincipal must not exceed maxPrincipal");
        if (r.minInterestRate().compareTo(r.maxInterestRate()) > 0)
            throw CbaException.badRequest("INVALID_RANGE", "minInterestRate must not exceed maxInterestRate");
        if (r.defaultInterestRate().compareTo(r.minInterestRate()) < 0
                || r.defaultInterestRate().compareTo(r.maxInterestRate()) > 0)
            throw CbaException.badRequest("INVALID_RANGE", "defaultInterestRate must be within [minInterestRate, maxInterestRate]");
        if (r.minTermMonths() > r.maxTermMonths())
            throw CbaException.badRequest("INVALID_RANGE", "minTermMonths must not exceed maxTermMonths");
    }

    private GlAccount resolveGl(UUID id) {
        if (id == null) return null;
        return glAccountRepository.findById(id)
                .orElseThrow(() -> CbaException.notFound("GlAccount", id));
    }

    private Fund requireFund(UUID id) {
        return fundRepository.findById(id)
                .orElseThrow(() -> CbaException.notFound("Fund", id));
    }

    // ── Audit values: facts only, never the entity (audit_log is append-only) ──

    private static AuditValues auditOf(DepositProduct e) {
        return AuditValues.builder()
                .put("name", e.getName())
                .put("shortName", e.getShortName())
                .put("description", e.getDescription())
                .put("accountType", e.getAccountType())
                .put("currencyCode", e.getCurrencyCode())
                .put("minimumBalance", e.getMinimumBalance())
                .put("minRequiredOpeningBalance", e.getMinRequiredOpeningBalance())
                .put("interestRate", e.getInterestRate())
                .put("interestCompounding", e.getInterestCompounding())
                .put("interestPostingPeriodType", e.getInterestPostingPeriodType())
                .put("daysInYearType", e.getDaysInYearType())
                .put("daysInMonthType", e.getDaysInMonthType())
                .put("lockinPeriodFrequency", e.getLockinPeriodFrequency())
                .put("lockinPeriodFrequencyType", e.getLockinPeriodFrequencyType())
                .put("withdrawalFeeForTransfers", e.isWithdrawalFeeForTransfers())
                .put("allowOverdraft", e.isAllowOverdraft())
                .put("overdraftLimit", e.getOverdraftLimit())
                .put("nominalAnnualInterestRateOverdraft", e.getNominalAnnualInterestRateOverdraft())
                .put("minOverdraftForInterestCalculation", e.getMinOverdraftForInterestCalculation())
                .put("accountingType", e.getAccountingType())
                .put("savingsReferenceAccountId", e.getSavingsReferenceAccount() == null ? null : e.getSavingsReferenceAccount().getId())
                .put("savingsControlAccountId", e.getSavingsControlAccount() == null ? null : e.getSavingsControlAccount().getId())
                .put("transfersInSuspenseAccountId", e.getTransfersInSuspenseAccount() == null ? null : e.getTransfersInSuspenseAccount().getId())
                .put("interestOnSavingsAccountId", e.getInterestOnSavingsAccount() == null ? null : e.getInterestOnSavingsAccount().getId())
                .put("incomeFromFeesAccountId", e.getIncomeFromFeesAccount() == null ? null : e.getIncomeFromFeesAccount().getId())
                .put("incomeFromPenaltiesAccountId", e.getIncomeFromPenaltiesAccount() == null ? null : e.getIncomeFromPenaltiesAccount().getId())
                .put("writeOffAccountId", e.getWriteOffAccount() == null ? null : e.getWriteOffAccount().getId())
                .put("overdraftPortfolioControlAccountId", e.getOverdraftPortfolioControlAccount() == null ? null : e.getOverdraftPortfolioControlAccount().getId())
                .put("chargeIds", e.getCharges() == null ? null : e.getCharges().stream().map(x -> x.getId()).toList())
                .put("active", e.isActive())
                .build();
    }

    private static AuditValues auditOf(LoanProduct e) {
        return AuditValues.builder()
                .put("name", e.getName())
                .put("shortName", e.getShortName())
                .put("description", e.getDescription())
                .put("currencyCode", e.getCurrencyCode())
                .put("fundId", e.getFund() == null ? null : e.getFund().getId())
                .put("minPrincipal", e.getMinPrincipal())
                .put("maxPrincipal", e.getMaxPrincipal())
                .put("defaultPrincipal", e.getDefaultPrincipal())
                .put("installmentAmountInMultiplesOf", e.getInstallmentAmountInMultiplesOf())
                .put("minInterestRate", e.getMinInterestRate())
                .put("maxInterestRate", e.getMaxInterestRate())
                .put("defaultInterestRate", e.getDefaultInterestRate())
                .put("interestRateFrequencyType", e.getInterestRateFrequencyType())
                .put("interestType", e.getInterestType())
                .put("amortizationType", e.getAmortizationType())
                .put("interestCalculationPeriodType", e.getInterestCalculationPeriodType())
                .put("daysInYearType", e.getDaysInYearType())
                .put("daysInMonthType", e.getDaysInMonthType())
                .put("numberOfRepayments", e.getNumberOfRepayments())
                .put("repaymentEvery", e.getRepaymentEvery())
                .put("repaymentFrequencyType", e.getRepaymentFrequencyType())
                .put("repaymentType", e.getRepaymentType())
                .put("minTermMonths", e.getMinTermMonths())
                .put("maxTermMonths", e.getMaxTermMonths())
                .put("graceOnPrincipalPayment", e.getGraceOnPrincipalPayment())
                .put("graceOnInterestPayment", e.getGraceOnInterestPayment())
                .put("graceOnInterestCharged", e.getGraceOnInterestCharged())
                .put("graceOnArrearsAgeing", e.getGraceOnArrearsAgeing())
                .put("inArrearsTolerance", e.getInArrearsTolerance())
                .put("originationFee", e.getOriginationFee())
                .put("latePaymentFee", e.getLatePaymentFee())
                .put("lgdPercentage", e.getLgdPercentage())
                .put("fundSourceAccountId", e.getFundSourceAccount() == null ? null : e.getFundSourceAccount().getId())
                .put("loanPortfolioAccountId", e.getLoanPortfolioAccount() == null ? null : e.getLoanPortfolioAccount().getId())
                .put("transfersInSuspenseAccountId", e.getTransfersInSuspenseAccount() == null ? null : e.getTransfersInSuspenseAccount().getId())
                .put("interestOnLoanAccountId", e.getInterestOnLoanAccount() == null ? null : e.getInterestOnLoanAccount().getId())
                .put("incomeFromFeesAccountId", e.getIncomeFromFeesAccount() == null ? null : e.getIncomeFromFeesAccount().getId())
                .put("incomeFromPenaltiesAccountId", e.getIncomeFromPenaltiesAccount() == null ? null : e.getIncomeFromPenaltiesAccount().getId())
                .put("writeOffAccountId", e.getWriteOffAccount() == null ? null : e.getWriteOffAccount().getId())
                .put("overpaymentLiabilityAccountId", e.getOverpaymentLiabilityAccount() == null ? null : e.getOverpaymentLiabilityAccount().getId())
                .put("chargeIds", e.getCharges() == null ? null : e.getCharges().stream().map(x -> x.getId()).toList())
                .put("active", e.isActive())
                .build();
    }
}
