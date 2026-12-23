package com.cba.loan;


import com.cba.common.time.BankTime;
import com.cba.common.reference.ReferenceKind;
import com.cba.common.reference.ReferenceNumbers;
import com.cba.account.Account;
import com.cba.account.AccountRepository;
import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.charge.ChargeDefinition;
import com.cba.charge.LoanCharge;
import com.cba.charge.LoanChargeRepository;
import com.cba.common.exception.CbaException;
import com.cba.customer.Customer;
import com.cba.customer.CustomerRepository;
import com.cba.customer.KycStatus;
import com.cba.loan.dto.LoanApplicationRequest;
import com.cba.loan.dto.LoanRepaymentRequest;
import com.cba.loan.dto.LoanRepaymentResponse;
import com.cba.loan.dto.LoanResponse;
import com.cba.loan.dto.RepaymentScheduleResponse;
import com.cba.loan.dto.ForecloseRequest;
import com.cba.loan.dto.ForeclosureQuote;
import com.cba.loan.dto.WaiveInterestRequest;
import com.cba.loan.dto.WriteOffRequest;
import com.cba.notification.LoanEvent;
import com.cba.product.LoanProduct;
import com.cba.product.LoanProductRepository;
import com.cba.system.GlobalConfigurationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class LoanService {

    private final LoanRepository loanRepository;
    private final ReferenceNumbers referenceNumbers;
    private final CustomerRepository customerRepository;
    private final LoanProductRepository loanProductRepository;
    private final AccountRepository accountRepository;
    private final RepaymentScheduleEngine scheduleEngine;
    private final AuditLogService auditLogService;
    private final com.cba.audit.DecisionReasonService decisionReasons;
    private final ApplicationEventPublisher eventPublisher;
    private final LoanGlPosting loanGlPosting;
    private final LoanChargeRepository loanChargeRepository;
    private final com.cba.charge.ChargeCapGuard chargeCapGuard;
    private final LoanAccrualService loanAccrualService;
    private final ScheduleRounding scheduleRounding;
    private final LoanImpairmentService loanImpairmentService;
    private final GlobalConfigurationRepository globalConfigRepository;

    private static final String LOAN_TYPE = "LN";
    /** Global configuration: enforce CBN's "fully provided for at least a year" before a write-off. */
    static final String CBN_WRITE_OFF_RULES = "enforce-cbn-write-off-rules";

    @Transactional
    public LoanResponse applyForLoan(LoanApplicationRequest request) {
        Customer customer = customerRepository.findById(request.customerId())
            .orElseThrow(() -> CbaException.notFound("Customer", request.customerId()));

        if (customer.getKycStatus() != KycStatus.ACTIVE) {
            throw CbaException.badRequest("CUSTOMER_NOT_KYC_ACTIVE",
                "Customer must have active KYC to apply for a loan");
        }

        LoanProduct product = loanProductRepository.findById(request.productId())
            .orElseThrow(() -> CbaException.notFound("LoanProduct", request.productId()));

        validateLoanParameters(request, product);

        Account linkedAccount = accountRepository.findById(request.linkedAccountId())
            .orElseThrow(() -> CbaException.notFound("Account", request.linkedAccountId()));
        requireGroupMember(request.groupId(), customer.getId());

        Loan loan = new Loan();
        loan.setLoanAccountNumber(referenceNumbers.next(ReferenceKind.LOAN));
        loan.setCustomer(customer);
        loan.setProduct(product);
        loan.setLinkedAccount(linkedAccount);
        loan.setPrincipalAmount(request.principalAmount());
        loan.setInterestRate(product.getDefaultInterestRate());
        loan.setTermMonths(request.termMonths());
        loan.setNotes(request.notes());
        loan.setGroupId(request.groupId());

        Loan saved = loanRepository.save(loan);

        auditLogService.log("LOAN", saved.getId().toString(), "APPLIED", null,
                AuditValues.of("customerId", request.customerId(), "productId", request.productId(),
                        "linkedAccountId", request.linkedAccountId(), "principalAmount", request.principalAmount(),
                        "termMonths", request.termMonths(), "groupId", request.groupId()));
        eventPublisher.publishEvent(new LoanEvent(this, saved.getId(), customer.getId(), LoanEvent.Type.APPLIED));

        log.info("Loan application submitted: {}", saved.getLoanAccountNumber());
        return toResponse(saved);
    }

    @Transactional
    public LoanResponse approveLoan(UUID id, String approvedBy) {
        Loan loan = lockedLoan(id);

        if (loan.getStatus() != LoanStatus.SUBMITTED && loan.getStatus() != LoanStatus.UNDER_REVIEW) {
            throw CbaException.badRequest("INVALID_LOAN_STATE",
                "Loan can only be approved from SUBMITTED or UNDER_REVIEW state");
        }
        if (loan.getGroupId() != null) requireGroupMember(loan.getGroupId(), loan.getCustomer().getId());

        loan.setStatus(LoanStatus.APPROVED);
        loan.setApprovedAmount(loan.getPrincipalAmount());
        loan.setApprovalDate(BankTime.today());
        loan.setApprovedBy(approvedBy);

        Loan saved = loanRepository.save(loan);
        auditLogService.log("LOAN", id.toString(), "APPROVED", LoanStatus.SUBMITTED.name(), LoanStatus.APPROVED.name());
        eventPublisher.publishEvent(new LoanEvent(this, id, loan.getCustomer().getId(), LoanEvent.Type.APPROVED));

        log.info("Loan approved: {}", saved.getLoanAccountNumber());
        return toResponse(saved);
    }

    @Transactional
    public LoanResponse disburseLoan(UUID id) {
        Loan loan = lockedLoan(id);

        if (loan.getStatus() != LoanStatus.APPROVED) {
            throw CbaException.badRequest("INVALID_LOAN_STATE", "Loan must be APPROVED before disbursement");
        }
        if (loan.getGroupId() != null) requireGroupMember(loan.getGroupId(), loan.getCustomer().getId());

        BigDecimal amount = loan.getApprovedAmount();
        LocalDate today = BankTime.today();

        // Origination fees: the product's fee plus disbursement charges added to the loan.
        // Deducted from the proceeds and deferred (IFRS 9 B5.4.2).
        List<LoanCharge> feeCharges = loanChargeRepository.findByLoanIdOrderByCreatedAtAsc(id).stream()
            .filter(c -> c.getChargeTimeType() == ChargeDefinition.ChargeTimeType.DISBURSEMENT
                && !c.isPaid() && !c.isWaived())
            .toList();
        BigDecimal productFee = loan.getProduct().getOriginationFee() != null
            ? loan.getProduct().getOriginationFee() : BigDecimal.ZERO;
        BigDecimal fee = feeCharges.stream().map(LoanCharge::getAmountOutstanding)
            .reduce(productFee, BigDecimal::add);
        // L.4: the product fee and the disbursement charges together within the management-fee and total caps.
        chargeCapGuard.requireOriginationWithinCaps(loan, today);
        if (fee.compareTo(amount) >= 0) {
            throw CbaException.badRequest("ORIGINATION_FEE_EXCEEDS_PRINCIPAL",
                "Origination fees " + fee + " are not less than the amount lent " + amount);
        }

        // Credits the linked account with amount − fee (lock, status check, transaction
        // record) and posts DR portfolio / CR savings control / CR deferred loan fees.
        loanGlPosting.postDisbursement(loan, amount, fee, today);
        settleOriginationFees(loan, feeCharges, productFee);

        // Build repayment schedule; each period carries its effective-interest share of the fee.
        LocalDate firstDueDate = today.plusMonths(1);
        List<LoanRepaymentSchedule> schedule = scheduleEngine.generateAnnuitySchedule(
            loan, amount, loan.getInterestRate(), loan.getTermMonths(), firstDueDate);
        double effectiveRate = EffectiveInterest.dailyRate(amount.subtract(fee).doubleValue(), today, schedule);
        List<BigDecimal> feeShares = EffectiveInterest.feeAmortisation(amount, fee, today, schedule, effectiveRate);
        for (int k = 0; k < schedule.size(); k++) {
            schedule.get(k).setFeeAmortisation(feeShares.get(k));
        }

        loan.setStatus(LoanStatus.ACTIVE);
        loan.setOutstandingBalance(amount);
        loan.setDisbursementDate(today);
        loan.setInterestAccruedThrough(today);
        loan.setDeferredFee(fee);
        loan.setDeferredFeeRemaining(fee);
        loan.setEffectiveDailyRate(effectiveRate);
        loan.setMaturityDate(firstDueDate.plusMonths(loan.getTermMonths() - 1L));
        loan.getRepaymentSchedule().clear();
        loan.getRepaymentSchedule().addAll(schedule);

        Loan saved = loanRepository.save(loan);
        auditLogService.log("LOAN", id.toString(), "DISBURSED", LoanStatus.APPROVED.name(), LoanStatus.ACTIVE.name());
        eventPublisher.publishEvent(new LoanEvent(this, id, loan.getCustomer().getId(), LoanEvent.Type.DISBURSED));

        log.info("Loan disbursed: {} — amount={}", saved.getLoanAccountNumber(), amount);
        return toResponse(saved);
    }

    @Transactional(readOnly = true)
    public LoanResponse getLoan(UUID id) {
        return toResponse(findById(id));
    }

    @Transactional(readOnly = true)
    public Page<LoanResponse> listLoans(Pageable pageable) {
        return listLoans(null, null, pageable);
    }

    /** Staff loan list, optionally narrowed to one customer and/or one status. */
    @Transactional(readOnly = true)
    public Page<LoanResponse> listLoans(UUID customerId, LoanStatus status, Pageable pageable) {
        Page<Loan> page;
        if (customerId != null && status != null) {
            page = loanRepository.findByCustomerIdAndStatus(customerId, status, pageable);
        } else if (customerId != null) {
            page = loanRepository.findByCustomerId(customerId, pageable);
        } else if (status != null) {
            page = loanRepository.findByStatus(status, pageable);
        } else {
            page = loanRepository.findAll(pageable);
        }
        return page.map(this::toResponse);
    }

    @Transactional(readOnly = true)
    public Page<LoanResponse> getCustomerLoans(UUID customerId, Pageable pageable) {
        return loanRepository.findByCustomerId(customerId, pageable).map(this::toResponse);
    }

    @Transactional(readOnly = true)
    public List<RepaymentScheduleResponse> getRepaymentSchedule(UUID loanId) {
        Loan loan = findById(loanId);
        return loan.getRepaymentSchedule().stream().map(this::toScheduleResponse).toList();
    }

    @Transactional
    public LoanRepaymentResponse makeRepayment(UUID loanId, LoanRepaymentRequest request) {
        Loan loan = lockedLoan(loanId);
        requireWholeMinorUnits(request.amount(), loan.getProduct().getCurrencyCode(), "Repayment");

        if (loan.getStatus() == LoanStatus.WRITTEN_OFF) {
            return recover(loan, request);
        }
        if (loan.getStatus() != LoanStatus.ACTIVE && loan.getStatus() != LoanStatus.IN_ARREARS) {
            throw CbaException.badRequest("INVALID_LOAN_STATE",
                    "Loan must be ACTIVE, IN_ARREARS or WRITTEN_OFF to accept repayments");
        }

        LocalDate date = paymentDate(loan, request.paymentDate());
        LoanPaymentSource source = LoanPaymentSource.of(
                request.paymentMethod(), request.sourceAccountId(), request.tellerSessionId());
        BigDecimal payment = request.amount();
        Repaid repaid = repay(loan, payment, source, date, "Loan repayment " + loan.getLoanAccountNumber());
        Loan saved = repaid.loan();
        return new LoanRepaymentResponse(
                saved.getId(), saved.getLoanAccountNumber(),
                payment, repaid.allocation().principal(), repaid.allocation().interest(), repaid.allocation().fees(),
                saved.getOutstandingBalance(), date,
                source.method().name(), request.referenceNumber());
    }

    /**
     * One line of a collection sheet (G.1 G1b): {@code amount} repaid on {@code loanId} from {@code source} on the
     * meeting date — the same checks, accrual, allocation and journal as {@link #makeRepayment}, called by the
     * group's save inside its own transaction. Only a running loan (ACTIVE / IN_ARREARS); a written-off loan's
     * recoveries go through the loan's own repayment screen.
     *
     * @return the repayment's journal transaction id
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public String repayFromSheet(UUID loanId, BigDecimal amount, LoanPaymentSource source, LocalDate date,
                                 String description) {
        Loan loan = lockedLoan(loanId);
        requireOpen(loan, "be repaid from a collection sheet");
        return repay(loan, amount, source, paymentDate(loan, date), description).journalTransactionId();
    }

    /** A repayment made: the loan as saved, how the money was split, and its journal transaction id. */
    private record Repaid(Loan loan, LoanGlPosting.Allocation allocation, String journalTransactionId) {}

    /** Takes {@code payment} from {@code source} for a running loan, clears what it pays and posts the journal. */
    private Repaid repay(Loan loan, BigDecimal payment, LoanPaymentSource source, LocalDate date, String description) {
        // Money the schedule does not owe has nowhere to go in the ledger: reject it
        // rather than take it from the customer and lose it.
        BigDecimal owed = scheduledOutstanding(loan);
        if (payment.compareTo(owed) > 0) {
            throw CbaException.badRequest("REPAYMENT_EXCEEDS_OUTSTANDING",
                    "Repayment " + payment + " exceeds the " + owed + " still owed on the schedule");
        }

        // Income up to the payment date first, so the receivable (and any suspense) is current.
        loanAccrualService.accrueThrough(loan, date);

        LoanGlPosting.Allocation allocation = allocate(loan, payment, date);
        String journalTransactionId = loanGlPosting.postRepayment(loan, source, allocation, date, "RPMT", description);
        releaseSuspense(loan, allocation.interest(), date);

        loan.setOutstandingBalance(loan.getOutstandingBalance().subtract(allocation.principal()));
        if (loan.getOutstandingBalance().signum() <= 0) {
            loan.setOutstandingBalance(BigDecimal.ZERO);
            loan.setStatus(LoanStatus.CLOSED_OBLIGATIONS_MET);
            loanAccrualService.closeOut(loan, date);
            loanImpairmentService.release(loan, date);
        }

        Loan saved = loanRepository.save(loan);
        auditLogService.log("LOAN", loan.getId().toString(), "REPAYMENT", null,
                AuditValues.of("amount", payment, "principalPortion", allocation.principal(),
                        "interestPortion", allocation.interest(), "feePortion", allocation.fees(),
                        "paymentMethod", source.method().name()));
        return new Repaid(saved, allocation, journalTransactionId);
    }

    /**
     * Cash collected on a written-off loan. Its balances are off the books, so nothing is
     * cleared: the cash is an impairment gain (IFRS 9 §5.5.8). It is still applied to the
     * schedule, which keeps the borrower's legal debt, and capped at that debt.
     */
    private LoanRepaymentResponse recover(Loan loan, LoanRepaymentRequest request) {
        LocalDate date = paymentDate(loan, request.paymentDate());
        if (loan.getWrittenOffOn() != null && date.isBefore(loan.getWrittenOffOn())) {
            throw CbaException.badRequest("PAYMENT_BEFORE_WRITE_OFF",
                    "Payment date " + date + " is before the write-off on " + loan.getWrittenOffOn());
        }
        LoanPaymentSource source = LoanPaymentSource.of(
                request.paymentMethod(), request.sourceAccountId(), request.tellerSessionId());
        BigDecimal payment = request.amount();
        BigDecimal owed = scheduledOutstanding(loan);
        if (payment.compareTo(owed) > 0) {
            throw CbaException.badRequest("REPAYMENT_EXCEEDS_OUTSTANDING",
                    "Recovery " + payment + " exceeds the " + owed + " the borrower still owes");
        }
        LoanGlPosting.Allocation allocation = allocate(loan, payment, date);
        loanGlPosting.postRecovery(loan, source, payment, date);
        loan.setRecoveredAmount(loan.getRecoveredAmount().add(payment));

        Loan saved = loanRepository.save(loan);
        auditLogService.log("LOAN", loan.getId().toString(), "RECOVERY", null,
                AuditValues.of("amount", payment, "recoveredToDate", saved.getRecoveredAmount(),
                        "paymentMethod", source.method().name()));
        return new LoanRepaymentResponse(
                saved.getId(), saved.getLoanAccountNumber(),
                payment, allocation.principal(), allocation.interest(), allocation.fees(),
                saved.getOutstandingBalance(), date,
                source.method().name(), request.referenceNumber());
    }

    /**
     * Applies {@code payment} to unpaid instalments in due-date order, each one's fees,
     * then interest, then principal (Fineract's default strategy), and returns the split.
     */
    private LoanGlPosting.Allocation allocate(Loan loan, BigDecimal payment, LocalDate date) {
        BigDecimal remaining = payment;
        BigDecimal fees = BigDecimal.ZERO, interest = BigDecimal.ZERO, principal = BigDecimal.ZERO;
        for (LoanRepaymentSchedule i : loan.getRepaymentSchedule()) {
            if (remaining.signum() == 0) break;
            if (i.isSettled()) continue;

            BigDecimal fee = i.unpaidFees().min(remaining);
            remaining = remaining.subtract(fee);
            BigDecimal intr = i.unpaidInterest().min(remaining);
            remaining = remaining.subtract(intr);
            BigDecimal prin = i.unpaidPrincipal().min(remaining);
            remaining = remaining.subtract(prin);

            i.setFeesPaid(i.getFeesPaid().add(fee));
            i.setInterestPaid(i.getInterestPaid().add(intr));
            i.setPrincipalPaid(i.getPrincipalPaid().add(prin));
            i.refreshStatus(date);
            fees = fees.add(fee);
            interest = interest.add(intr);
            principal = principal.add(prin);
        }
        return new LoanGlPosting.Allocation(principal, interest, fees);
    }

    /** Settles the loan early for the foreclosure quote, collected from the borrower. */
    @Transactional(readOnly = true)
    public ForeclosureQuote getForeclosureQuote(UUID loanId, LocalDate date) {
        Loan loan = findById(loanId);
        requireOpen(loan, "be foreclosed");
        return quote(loan, date != null ? date : BankTime.today());
    }

    private ForeclosureQuote quote(Loan loan, LocalDate date) {
        return payoff(loan, date).quote();
    }

    /** The quote the borrower pays, and the interest earned to date it was rounded from. */
    private record Payoff(ForeclosureQuote quote, BigDecimal earnedInterest) {}

    /**
     * Interest and scheduled fees due by {@code date}, plus the interest earned so far in
     * the current period (already accrued as income) — but not interest of later days.
     * The total is a whole minor unit of the loan's currency (L.2): rounded HALF_EVEN, the
     * difference in interest, so principal, fees and charges are paid exactly. Where that
     * would leave interest below zero, the total is rounded up instead.
     */
    private Payoff payoff(Loan loan, LocalDate date) {
        BigDecimal interest = BigDecimal.ZERO, fees = BigDecimal.ZERO;
        LocalDate periodStart = loan.getDisbursementDate();
        for (LoanRepaymentSchedule i : loan.getRepaymentSchedule()) {
            LocalDate start = periodStart;
            periodStart = i.getDueDate();
            if (i.isSettled()) continue;
            if (i.getDueDate().isAfter(date)) {
                BigDecimal earned = start == null ? BigDecimal.ZERO
                    : LoanAccrualService.accruedBy(i.getInterestDue(), start, i.getDueDate(), date)
                        .max(i.getInterestAccrued());
                interest = interest.add(earned.subtract(i.getInterestPaid()).subtract(i.getInterestWaived())
                        .max(BigDecimal.ZERO));
                continue;
            }
            interest = interest.add(i.unpaidInterest());
            fees = fees.add(i.unpaidFees());
        }
        BigDecimal charges = loanChargeRepository.findByLoanIdOrderByCreatedAtAsc(loan.getId()).stream()
                .filter(c -> c.getIncomeRecognizedOn() != null && !c.isPaid() && !c.isWaived())
                .map(LoanCharge::getAmountOutstanding)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal principal = loan.getOutstandingBalance();
        String currency = LoanGlPosting.currency(loan);
        int digits = RepaymentScheduleEngine.minorDigits(currency);
        BigDecimal others = principal.add(fees).add(charges);
        BigDecimal total = RepaymentScheduleEngine.toMinorUnit(others.add(interest), digits);
        if (total.compareTo(others) < 0) total = others.add(interest).setScale(digits, RoundingMode.CEILING);
        BigDecimal payable = total.subtract(others);
        return new Payoff(new ForeclosureQuote(loan.getId(), loan.getLoanAccountNumber(), date, currency,
                principal, payable, fees, charges, total), interest);
    }

    @Transactional
    public LoanResponse rejectLoan(UUID loanId, String reason) {
        Loan loan = lockedLoan(loanId);
        if (loan.getStatus() != LoanStatus.SUBMITTED && loan.getStatus() != LoanStatus.UNDER_REVIEW
                && loan.getStatus() != LoanStatus.APPROVED) {
            throw CbaException.badRequest("INVALID_LOAN_STATE",
                    "Only SUBMITTED, UNDER_REVIEW or APPROVED loans can be rejected");
        }
        LoanStatus old = loan.getStatus();
        loan.setStatus(LoanStatus.REJECTED);
        Loan saved = loanRepository.save(loan);
        UUID reasonId = decisionReasons.record("LOAN", loanId.toString(), "REJECTED", reason);
        auditLogService.log("LOAN", loanId.toString(), "REJECTED", AuditValues.text(old.name()),
                AuditValues.of("status", LoanStatus.REJECTED.name(), "reasonId", reasonId));
        return toResponse(saved);
    }

    /**
     * Writes a credit-impaired loan off (IFRS 9 §5.4.4): brings it current, remeasures its
     * expected credit losses, then derecognises its gross carrying amount against the
     * allowance. CBN: needs a board-approval reference and, unless {@value #CBN_WRITE_OFF_RULES}
     * is switched off, a prudential provision that has covered the principal for a year.
     * The balances written off are kept so the write-off can be undone.
     */
    @Transactional
    public LoanResponse writeOffLoan(UUID loanId, WriteOffRequest request) {
        Loan loan = lockedLoan(loanId);
        requireOpen(loan, "be written off");
        if (request.approvalReference() == null || request.approvalReference().isBlank()) {
            throw CbaException.badRequest("WRITE_OFF_APPROVAL_REQUIRED",
                    "A write-off needs the board (or delegated authority) approval reference");
        }
        LocalDate date = eventDate(loan, request.writeOffDate(), "Write-off");
        LoanStatus old = loan.getStatus();

        loanAccrualService.bringCurrent(loan, date);
        LoanImpairmentService.Measurement m = loanImpairmentService.remeasure(loan, date);
        if (m.stage() != 3) {
            throw CbaException.badRequest("WRITE_OFF_NOT_CREDIT_IMPAIRED",
                    "Loan " + loan.getLoanAccountNumber() + " is in stage " + m.stage() + " (" + loan.getDaysPastDue()
                            + " days past due): only a credit-impaired (stage 3) loan can be written off");
        }
        if (isConfigEnabled(CBN_WRITE_OFF_RULES)) {
            LocalDate since = loan.getFullyProvidedSince();
            if (since == null || since.isAfter(date.minusYears(1))) {
                throw CbaException.badRequest("WRITE_OFF_CBN_RULES_NOT_MET",
                        "CBN: a loan can be written off only after it has been fully provided for at least a year ("
                                + (since == null ? "it is not fully provided" : "fully provided since " + since)
                                + "). Switch off " + CBN_WRITE_OFF_RULES + " to override");
            }
        }

        BigDecimal fees = BigDecimal.ZERO, suspendedCharges = BigDecimal.ZERO;
        for (LoanCharge c : loanChargeRepository.findByLoanIdOrderByCreatedAtAsc(loanId)) {
            if (c.getIncomeRecognizedOn() == null || c.isPaid() || c.isWaived()) continue;
            fees = fees.add(c.getAmountOutstanding());
            if (c.isSuspended()) suspendedCharges = suspendedCharges.add(c.getAmountOutstanding());
        }
        LoanGlPosting.WriteOffAmounts amounts = new LoanGlPosting.WriteOffAmounts(
                loan.getOutstandingBalance(), LoanImpairmentService.interestReceivable(loan), fees,
                loan.getDeferredFeeRemaining(), loan.getInterestInSuspense().add(suspendedCharges),
                loan.getLossAllowance(), loan.getModificationDiscountRemaining());
        String transactionId = loanGlPosting.postWriteOff(loan, amounts, date);

        Map<String, BigDecimal> snapshot = new LinkedHashMap<>();
        snapshot.put("principal", loan.getOutstandingBalance());
        snapshot.put("interestInSuspense", loan.getInterestInSuspense());
        snapshot.put("deferredFeeRemaining", loan.getDeferredFeeRemaining());
        snapshot.put("modificationDiscountRemaining", loan.getModificationDiscountRemaining());
        snapshot.put("lossAllowance", loan.getLossAllowance());
        snapshot.put("prudentialProvision", loan.getPrudentialProvision());
        snapshot.put("eclStage", BigDecimal.valueOf(m.stage()));

        loan.setWriteOffSnapshot(snapshot);
        loan.setWriteOffTransactionId(transactionId);
        loan.setWrittenOffAmount(amounts.gross());
        loan.setRecoveredAmount(BigDecimal.ZERO);
        loan.setOutstandingBalance(BigDecimal.ZERO);
        loan.setInterestInSuspense(BigDecimal.ZERO);
        loan.setDeferredFeeRemaining(BigDecimal.ZERO);
        loan.setModificationDiscountRemaining(BigDecimal.ZERO);
        loan.setLossAllowance(BigDecimal.ZERO);
        loan.setPrudentialProvision(BigDecimal.ZERO);
        loan.setEclStage(null);
        loan.setStatus(LoanStatus.WRITTEN_OFF);
        loan.setWrittenOffOn(date);
        loan.setWriteOffReason(request.reason());
        loan.setWriteOffApprovalReference(request.approvalReference().trim());

        Loan saved = loanRepository.save(loan);
        UUID reasonId = decisionReasons.record("LOAN", loanId.toString(), "WRITE_OFF", request.reason());
        auditLogService.log("LOAN", loanId.toString(), "WRITE_OFF", AuditValues.text(old.name()),
                AuditValues.of("status", LoanStatus.WRITTEN_OFF.name(), "writtenOffAmount", amounts.gross(),
                        "allowanceUsed", amounts.allowance(), "approvalReference", saved.getWriteOffApprovalReference(),
                        "reasonId", reasonId));
        log.info("Loan written off: {} — {} against an allowance of {}",
                saved.getLoanAccountNumber(), amounts.gross(), amounts.allowance());
        return toResponse(saved);
    }

    /**
     * Undoes a write-off made in error: the write-off journal is reversed line for line,
     * dated the write-off date (so a closed GL period refuses it), and the balances come
     * back. Not once cash has been recovered: those recoveries are already income.
     */
    @Transactional
    public LoanResponse undoWriteOff(UUID loanId) {
        Loan loan = lockedLoan(loanId);

        if (loan.getStatus() != LoanStatus.WRITTEN_OFF) {
            throw CbaException.badRequest("INVALID_LOAN_STATE", "Only WRITTEN_OFF loans can be un-written-off");
        }
        if (loan.getRecoveredAmount().signum() > 0) {
            throw CbaException.badRequest("WRITE_OFF_HAS_RECOVERIES",
                    loan.getRecoveredAmount() + " has been recovered on loan " + loan.getLoanAccountNumber()
                            + " since the write-off; it cannot be undone");
        }

        if (loan.getWriteOffTransactionId() != null) {
            loanGlPosting.postWriteOffReversal(loan, loan.getWriteOffTransactionId(), loan.getWrittenOffOn());
        }
        Map<String, BigDecimal> snapshot = loan.getWriteOffSnapshot();
        if (snapshot != null) {
            loan.setOutstandingBalance(snapshot.getOrDefault("principal", BigDecimal.ZERO));
            loan.setInterestInSuspense(snapshot.getOrDefault("interestInSuspense", BigDecimal.ZERO));
            loan.setDeferredFeeRemaining(snapshot.getOrDefault("deferredFeeRemaining", BigDecimal.ZERO));
            loan.setModificationDiscountRemaining(snapshot.getOrDefault("modificationDiscountRemaining", BigDecimal.ZERO));
            loan.setLossAllowance(snapshot.getOrDefault("lossAllowance", BigDecimal.ZERO));
            loan.setPrudentialProvision(snapshot.getOrDefault("prudentialProvision", BigDecimal.ZERO));
            BigDecimal stage = snapshot.get("eclStage");
            loan.setEclStage(stage != null ? stage.intValue() : null);
        } else {
            // Written off before write-offs posted to the GL: nothing to reverse.
            loan.setOutstandingBalance(loan.getRepaymentSchedule().stream()
                    .filter(s -> !s.isSettled())
                    .map(LoanRepaymentSchedule::unpaidPrincipal)
                    .reduce(BigDecimal.ZERO, BigDecimal::add));
        }
        LoanAccrualService.updateArrears(loan, BankTime.today());
        loan.setWrittenOffOn(null);
        loan.setWriteOffReason(null);
        loan.setWriteOffApprovalReference(null);
        loan.setWrittenOffAmount(null);
        loan.setWriteOffTransactionId(null);
        loan.setWriteOffSnapshot(null);

        Loan saved = loanRepository.save(loan);
        auditLogService.log("LOAN", loanId.toString(), "UNDO_WRITE_OFF", LoanStatus.WRITTEN_OFF.name(), saved.getStatus().name());
        log.info("Loan write-off reversed: {}", saved.getLoanAccountNumber());
        return toResponse(saved);
    }

    /**
     * Waives interest on an open loan. Interest accrued and not paid is derecognised: the
     * bank releases the borrower from it (IFRS 9 §3.2.3(a)); the part held in suspense was
     * never income (CBN), the rest is a loss. With scope ALL, interest not yet accrued is
     * given up too: that modifies the loan's cash flows (§5.4.3), so its gross carrying
     * amount falls to the present value of the new cash flows at the original effective
     * rate, the difference is a loss now, and the discount unwinds into interest income
     * over the remaining term. A non-performing loan's future interest would only ever have
     * been income on receipt (CBN suspense), so giving it up there is no loss. Expected
     * credit losses are then remeasured on what is left.
     */
    @Transactional
    public LoanResponse waiveInterest(UUID loanId, WaiveInterestRequest request) {
        Loan loan = lockedLoan(loanId);
        requireOpen(loan, "have interest waived");
        LocalDate date = eventDate(loan, request.waiveDate(), "Waiver");
        if (loan.getInterestAccruedThrough() != null && date.isBefore(loan.getInterestAccruedThrough())) {
            throw CbaException.badRequest("WAIVE_DATE_BEFORE_LAST_ACCRUAL", "Interest on loan "
                    + loan.getLoanAccountNumber() + " has accrued to " + loan.getInterestAccruedThrough()
                    + "; a waiver can't be dated before that");
        }
        WaiveInterestRequest.Scope scope = request.scope() != null ? request.scope() : WaiveInterestRequest.Scope.ALL;

        loanAccrualService.bringCurrent(loan, date);
        // The original effective rate, from the contractual schedule before it changes.
        double rate = EffectiveInterest.originalDailyRate(loan);
        loan.setEffectiveDailyRate(rate);

        BigDecimal accruedWaived = BigDecimal.ZERO, futureWaived = BigDecimal.ZERO;
        List<EffectiveInterest.CashFlow> givenUp = new ArrayList<>();
        for (LoanRepaymentSchedule i : loan.getRepaymentSchedule()) {
            if (i.isSettled()) continue;
            BigDecimal accrued = i.interestReceivable().max(BigDecimal.ZERO);
            i.setInterestWaived(i.getInterestWaived().add(accrued));
            accruedWaived = accruedWaived.add(accrued);
            if (scope == WaiveInterestRequest.Scope.ALL) {
                // Interest not yet accrued (and not already received ahead) leaves the schedule.
                BigDecimal covered = i.getInterestAccrued().max(i.getInterestPaid().add(i.getInterestWaived()));
                BigDecimal future = i.getInterestDue().subtract(covered).max(BigDecimal.ZERO);
                if (future.signum() > 0) {
                    i.setInterestDue(i.getInterestDue().subtract(future));
                    i.setInterestCancelled(i.getInterestCancelled().add(future));
                    futureWaived = futureWaived.add(future);
                    givenUp.add(new EffectiveInterest.CashFlow(i.getDueDate(), future));
                }
            }
            i.refreshStatus(date);
        }
        if (accruedWaived.add(futureWaived).signum() == 0) {
            throw CbaException.badRequest("NOTHING_TO_WAIVE", "Loan " + loan.getLoanAccountNumber()
                    + " has no " + (scope == WaiveInterestRequest.Scope.ALL ? "" : "accrued ") + "interest to waive");
        }

        BigDecimal fromSuspense = accruedWaived.min(loan.getInterestInSuspense());
        BigDecimal accruedLoss = accruedWaived.subtract(fromSuspense);
        loanGlPosting.postInterestWaiver(loan, fromSuspense, accruedLoss, date);
        loan.setInterestInSuspense(loan.getInterestInSuspense().subtract(fromSuspense));

        BigDecimal modificationLoss = BigDecimal.ZERO;
        if (!givenUp.isEmpty() && !loan.isNonPerforming()) {
            modificationLoss = EffectiveInterest.presentValue(givenUp, date, rate);
            loanGlPosting.postModificationLoss(loan, modificationLoss, date);
            loan.setModificationDiscountRemaining(loan.getModificationDiscountRemaining().add(modificationLoss));
        }
        if (loan.getModificationDiscountRemaining().signum() > 0) {
            EffectiveInterest.spreadModificationDiscount(loan, date, rate, loan.getModificationDiscountRemaining());
        }
        // L.1: the interest left is what had accrued, to 4 decimal places — make what the borrower still owes whole.
        scheduleRounding.reround(loan, date);

        LoanAccrualService.updateArrears(loan, date);
        loanAccrualService.classify(loan, date);
        loanImpairmentService.remeasure(loan, date);

        Loan saved = loanRepository.save(loan);
        AuditValues.Builder audit = AuditValues.builder();
        audit.put("scope", scope.name());
        audit.put("waiveDate", date.toString());
        audit.put("accruedWaived", accruedWaived);
        audit.put("futureWaived", futureWaived);
        audit.put("fromSuspense", fromSuspense);
        audit.put("accruedLoss", accruedLoss);
        audit.put("modificationLoss", modificationLoss);
        if (request.approvalReference() != null && !request.approvalReference().isBlank()) {
            audit.put("approvalReference", request.approvalReference().trim());
        }
        audit.put("reasonId", decisionReasons.record("LOAN", loanId.toString(), "WAIVE_INTEREST", request.reason()));
        auditLogService.log("LOAN", loanId.toString(), "WAIVE_INTEREST", null, audit.build());
        log.info("Interest waived on loan {}: accrued {}, future {}, modification loss {}",
                saved.getLoanAccountNumber(), accruedWaived, futureWaived, modificationLoss);
        return toResponse(saved);
    }

    @Transactional
    public LoanResponse forecloseLoan(UUID loanId, ForecloseRequest request) {
        Loan loan = lockedLoan(loanId);

        requireOpen(loan, "be foreclosed");
        LocalDate date = paymentDate(loan, request.foreclosureDate());
        LoanPaymentSource source = LoanPaymentSource.of(
                request.paymentMethod(), request.sourceAccountId(), request.tellerSessionId());
        // Income up to the foreclosure date first: the quote collects interest earned so far.
        loanAccrualService.accrueThrough(loan, date);
        Payoff payoff = payoff(loan, date);
        ForeclosureQuote q = payoff.quote();

        // L.2: the payoff is a whole minor unit, so the interest collected differs from the
        // interest receivable by under one unit. The difference is settled on the instalment
        // it belongs to (the current period's, else the last one open). Collected less: the
        // accrual above it is taken back now — the difference between carrying amount and
        // consideration on derecognition goes to P&L (IFRS 9 §3.2.12), from suspense for a
        // non-performing loan (CBN: never to income), and before closeOut, which releases
        // whatever suspense is left. Collected more: closeOut books it as interest received
        // ahead of accrual.
        BigDecimal roundingDelta = q.interest().subtract(payoff.earnedInterest());
        LoanRepaymentSchedule roundingTarget = roundingTarget(loan, date);
        if (roundingDelta.signum() < 0) {
            BigDecimal shortfall = roundingDelta.negate();
            loanGlPosting.postAccrualCorrection(loan, shortfall, loan.isNonPerforming(), date);
            if (loan.isNonPerforming()) {
                loan.setInterestInSuspense(loan.getInterestInSuspense().subtract(shortfall).max(BigDecimal.ZERO));
            }
            if (roundingTarget != null) {
                roundingTarget.setInterestAccrued(roundingTarget.getInterestAccrued().subtract(shortfall).max(BigDecimal.ZERO));
            }
        }

        // The borrower pays the quote; it clears the portfolio, the receivables for
        // interest (due and accrued) and fees already due, and recognised charges.
        loanGlPosting.postRepayment(loan, source,
                new LoanGlPosting.Allocation(q.principal(), q.interest(), q.fees().add(q.charges())),
                date, "FCLS", "Loan foreclosure " + loan.getLoanAccountNumber());
        releaseSuspense(loan, q.interest(), date);

        // Instalments due by the date are paid in full. Later ones keep their principal
        // (paid now) and the interest earned to date; the rest of their interest and their
        // fees are cancelled: not yet earned, never recognised.
        BigDecimal cancelledInterest = BigDecimal.ZERO;
        for (LoanRepaymentSchedule i : loan.getRepaymentSchedule()) {
            if (i.isSettled()) continue;
            BigDecimal extra = i == roundingTarget ? roundingDelta.max(BigDecimal.ZERO) : BigDecimal.ZERO;
            if (i.getDueDate().isAfter(date)) {
                BigDecimal kept = i.getInterestAccrued().max(i.getInterestPaid().add(i.getInterestWaived())).add(extra);
                cancelledInterest = cancelledInterest.add(i.getInterestDue().subtract(kept).max(BigDecimal.ZERO));
                i.setInterestDue(kept);
                i.setInterestPaid(kept.subtract(i.getInterestWaived()));
                i.setFeesDue(i.getFeesPaid());
            } else {
                if (i == roundingTarget) i.setInterestDue(i.getInterestDue().add(roundingDelta));
                i.setInterestPaid(i.getInterestDue().subtract(i.getInterestWaived()));
                i.setFeesPaid(i.getFeesDue());
            }
            i.setPrincipalPaid(i.getPrincipalDue());
            i.refreshStatus(date);
        }
        // Recognised charges were just paid; charges not yet income are cancelled.
        for (LoanCharge c : loanChargeRepository.findByLoanIdOrderByCreatedAtAsc(loanId)) {
            if (c.isPaid() || c.isWaived() || c.getAmountOutstanding().signum() <= 0) continue;
            if (c.getIncomeRecognizedOn() != null) {
                c.setAmountPaid(c.getAmountPaid().add(c.getAmountOutstanding()));
                c.setPaid(true);
            } else {
                c.setAmountWaived(c.getAmountWaived().add(c.getAmountOutstanding()));
                c.setWaived(true);
            }
            c.setAmountOutstanding(BigDecimal.ZERO);
            loanChargeRepository.save(c);
        }

        // Settled: the origination fee still deferred is income now; the allowance is released.
        loanAccrualService.closeOut(loan, date);
        loanImpairmentService.release(loan, date);

        LoanStatus old = loan.getStatus();
        loan.setStatus(LoanStatus.FORECLOSED);
        loan.setOutstandingBalance(BigDecimal.ZERO);

        Loan saved = loanRepository.save(loan);
        UUID reasonId = decisionReasons.record("LOAN", loanId.toString(), "FORECLOSED", request.reason());
        auditLogService.log("LOAN", loanId.toString(), "FORECLOSED", AuditValues.text(old.name()),
            AuditValues.of("status", LoanStatus.FORECLOSED.name(), "amountPaid", q.total(),
                "cancelledFutureInterest", cancelledInterest, "reasonId", reasonId));
        log.info("Loan foreclosed: {} — paid {}", saved.getLoanAccountNumber(), q.total());
        return toResponse(saved);
    }

    /** The instalment a payoff's rounding difference belongs to: the current period's, else the last one still open. */
    private static LoanRepaymentSchedule roundingTarget(Loan loan, LocalDate date) {
        LoanRepaymentSchedule last = null;
        for (LoanRepaymentSchedule i : loan.getRepaymentSchedule()) {
            if (i.isSettled()) continue;
            if (i.getDueDate().isAfter(date)) return i;
            last = i;
        }
        return last;
    }

    /**
     * Interest received on a non-performing loan comes out of suspense into income: cash
     * basis (CBN). Up to what suspense holds; the rest was income already.
     */
    private void releaseSuspense(Loan loan, BigDecimal interestReceived, LocalDate date) {
        BigDecimal release = interestReceived.min(loan.getInterestInSuspense());
        if (release.signum() <= 0) return;
        loanGlPosting.postInterestSuspenseRelease(loan, release, date);
        loan.setInterestInSuspense(loan.getInterestInSuspense().subtract(release));
    }

    /**
     * Marks the disbursement charges paid (deducted from the proceeds) and records the
     * product's origination fee as a paid charge, so the charges tab shows what was taken.
     */
    private void settleOriginationFees(Loan loan, List<LoanCharge> feeCharges, BigDecimal productFee) {
        for (LoanCharge c : feeCharges) {
            c.setAmountPaid(c.getAmountPaid().add(c.getAmountOutstanding()));
            c.setAmountOutstanding(BigDecimal.ZERO);
            c.setPaid(true);
            loanChargeRepository.save(c);
        }
        if (productFee.signum() > 0) {
            LoanCharge c = new LoanCharge();
            c.setLoan(loan);
            c.setName("Origination fee");
            c.setCurrencyCode(LoanGlPosting.currency(loan));
            c.setChargeTimeType(ChargeDefinition.ChargeTimeType.DISBURSEMENT);
            c.setChargeCalculation(ChargeDefinition.ChargeCalculation.FLAT);
            c.setAmount(productFee);
            c.setAmountPaid(productFee);
            c.setAmountOutstanding(BigDecimal.ZERO);
            c.setPaid(true);
            loanChargeRepository.save(c);
        }
    }

    // ── Schedule helpers ─────────────────────────────────────────────────────

    /** Everything still owed on the schedule: fees, interest and principal. */
    private static BigDecimal scheduledOutstanding(Loan loan) {
        return loan.getRepaymentSchedule().stream()
                .filter(i -> !i.isSettled())
                .map(LoanRepaymentSchedule::unpaid)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static void requireOpen(Loan loan, String action) {
        if (loan.getStatus() != LoanStatus.ACTIVE && loan.getStatus() != LoanStatus.IN_ARREARS) {
            throw CbaException.badRequest("INVALID_LOAN_STATE", "Only ACTIVE or IN_ARREARS loans can " + action);
        }
    }

    /** A write-off (or other event) date: defaults to today; never in the future or before disbursement. */
    private static LocalDate eventDate(Loan loan, LocalDate requested, String what) {
        LocalDate today = BankTime.today();
        LocalDate date = requested != null ? requested : today;
        if (date.isAfter(today)) {
            throw CbaException.badRequest("FUTURE_DATE", what + " date " + date + " is in the future");
        }
        if (loan.getDisbursementDate() != null && date.isBefore(loan.getDisbursementDate())) {
            throw CbaException.badRequest("DATE_BEFORE_DISBURSEMENT",
                    what + " date " + date + " is before the disbursement on " + loan.getDisbursementDate());
        }
        return date;
    }

    private boolean isConfigEnabled(String name) {
        return globalConfigRepository.findByName(name)
                .filter(c -> c.isEnabled() && Boolean.TRUE.equals(c.getBooleanValue())).isPresent();
    }

    /** Defaults to today; never in the future or before disbursement. */
    private static LocalDate paymentDate(Loan loan, LocalDate requested) {
        LocalDate today = BankTime.today();
        LocalDate date = requested != null ? requested : today;
        if (date.isAfter(today)) {
            throw CbaException.badRequest("FUTURE_PAYMENT_DATE", "Payment date " + date + " is in the future");
        }
        if (loan.getDisbursementDate() != null && date.isBefore(loan.getDisbursementDate())) {
            throw CbaException.badRequest("PAYMENT_BEFORE_DISBURSEMENT",
                    "Payment date " + date + " is before the disbursement on " + loan.getDisbursementDate());
        }
        return date;
    }

    private void validateLoanParameters(LoanApplicationRequest req, LoanProduct product) {
        requireWholeMinorUnits(req.principalAmount(), product.getCurrencyCode(), "Principal");
        if (req.principalAmount().compareTo(product.getMinPrincipal()) < 0 ||
            req.principalAmount().compareTo(product.getMaxPrincipal()) > 0) {
            throw CbaException.badRequest("LOAN_AMOUNT_OUT_OF_RANGE",
                "Principal must be between " + product.getMinPrincipal() + " and " + product.getMaxPrincipal());
        }
        if (req.termMonths() < product.getMinTermMonths() || req.termMonths() > product.getMaxTermMonths()) {
            throw CbaException.badRequest("LOAN_TERM_OUT_OF_RANGE",
                "Term must be between " + product.getMinTermMonths() + " and " + product.getMaxTermMonths() + " months");
        }
    }

    /**
     * A loan through a group (G.1): the group must exist and be ACTIVE, and the borrower one of its active members —
     * checked at application, approval and disbursement, with the membership row locked (the member's removal
     * takes the same lock). The loan stays the member's own contract; the group only shares responsibility for it.
     */
    private void requireGroupMember(UUID groupId, UUID customerId) {
        if (groupId == null) return;
        String status = loanRepository.groupStatus(groupId)
                .orElseThrow(() -> CbaException.notFound("Group", groupId));
        if (!"ACTIVE".equals(status)) {
            throw CbaException.conflict("INVALID_GROUP_STATE",
                    "A loan can be taken through an active group only; this group is " + status);
        }
        if (!loanRepository.lockGroupMembership(groupId, customerId).orElse(false)) {
            throw CbaException.badRequest("NOT_A_GROUP_MEMBER",
                    "The borrower is not an active member of the group");
        }
    }

    /**
     * L.1: money that changes hands is a whole minor unit of the loan's currency (kobo, cents) — a schedule, a payment
     * and the amount lent alike. A fraction can't be paid in cash or from an account, and on a schedule it leaves an
     * instalment that can never be settled.
     */
    private static void requireWholeMinorUnits(BigDecimal amount, String currencyCode, String what) {
        RepaymentScheduleEngine.requireWhole(amount, currencyCode, what);
    }

    private Loan findById(UUID id) {
        return loanRepository.findById(id)
            .orElseThrow(() -> CbaException.notFound("Loan", id));
    }

    /**
     * L.3: the loan, row-locked ({@code SELECT … FOR UPDATE}) for the rest of the transaction. Every path that moves
     * money on a loan or writes its schedule starts here, so writers on one loan run one at a time — a repayment that
     * pays only interest changes no {@code loans} column, so the loan's own version can't see a second one. Order:
     * the loan, then any account ({@code AccountService} locks it inside the posting).
     */
    private Loan lockedLoan(UUID loanId) {
        return loanRepository.findByIdForUpdate(loanId).orElseThrow(() -> CbaException.notFound("Loan", loanId.toString()));
    }

    LoanResponse toResponse(Loan l) {
        String customerName = l.getCustomer().getFirstName() + " " + l.getCustomer().getLastName();
        return new LoanResponse(
            l.getId(), l.getLoanAccountNumber(),
            l.getCustomer().getId(), customerName,
            l.getProduct().getName(), l.getProduct().getCurrencyCode(),
            l.getPrincipalAmount(), l.getApprovedAmount(), l.getOutstandingBalance(),
            l.getInterestRate(), l.getTermMonths(), l.getStatus(),
            l.getApplicationDate(), l.getApprovalDate(),
            l.getDisbursementDate(), l.getMaturityDate(),
            l.getDaysPastDue(), l.isNonPerforming(), l.getInterestInSuspense(), l.getDeferredFeeRemaining(),
            l.getEclStage(), l.getLossAllowance(), l.getPrudentialProvision(),
            l.getWrittenOffOn(), l.getWriteOffReason(), l.getWriteOffApprovalReference(),
            l.getWrittenOffAmount(), l.getRecoveredAmount(),
            l.getRepaymentSchedule().stream()
                .map(s -> s.getInterestWaived().add(s.getInterestCancelled()))
                .reduce(BigDecimal.ZERO, BigDecimal::add),
            l.getModificationDiscountRemaining(),
            l.getGroupId(),
            l.getGroupId() == null ? null : loanRepository.groupName(l.getGroupId()).orElse(null)
        );
    }

    RepaymentScheduleResponse toScheduleResponse(LoanRepaymentSchedule s) {
        return new RepaymentScheduleResponse(
            s.getId(), s.getInstallmentNo(), s.getDueDate(),
            s.getPrincipalDue(), s.getInterestDue(), s.getFeesDue(), s.getTotalDue(),
            s.getPrincipalPaid(), s.getInterestPaid(), s.getFeesPaid(), s.getTotalPaid(),
            s.getInterestWaived(), s.getInterestCancelled(),
            s.getStatus(), s.getPaidDate()
        );
    }
}
