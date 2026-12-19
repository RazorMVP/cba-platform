package com.cba.loan;


import com.cba.common.time.BankTime;
import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class LoanExtensionService {

    public record CreateGuarantorRequest(
        Guarantor.GuarantorType guarantorType,
        UUID customerId,
        String firstName, String lastName, String email,
        String mobileNumber, String addressLine1, String addressLine2,
        String city, String country
    ) {}

    public record CreateCollateralRequest(
        UUID collateralTypeCodeValueId,
        BigDecimal value,
        String description,
        String currencyCode
    ) {}

    public record RescheduleRequest(
        Integer rescheduleFromInstallment,
        BigDecimal newInterestRate,
        LocalDate adjustRepaymentDate,
        Integer graceOnPrincipal,
        Integer graceOnInterest,
        Integer extraTerms,
        boolean recalculateInterest,
        String comment
    ) {}

    public record ReagingRequest(
        Integer frequencyNumber,
        LoanReagingRequest.FrequencyType frequencyType,
        LocalDate startDate,
        Integer numberOfInstallments,
        boolean preview
    ) {}

    public record ReamortizationRequest(String comment) {}

    private final LoanRepository loanRepository;
    private final GuarantorRepository guarantorRepository;
    private final CollateralRepository collateralRepository;
    private final LoanRescheduleRepository rescheduleRepository;
    private final LoanReagingRepository reagingRepository;
    private final LoanReamortizationRepository reamortizationRepository;
    private final AuditLogService auditLogService;

    // ── Guarantors ────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Page<Guarantor> listGuarantors(UUID loanId, Pageable p) {
        findLoan(loanId);
        return guarantorRepository.findByLoanId(loanId, p);
    }

    @Transactional
    public Guarantor createGuarantor(UUID loanId, CreateGuarantorRequest req) {
        Loan loan = findLoan(loanId);
        Guarantor g = new Guarantor();
        g.setLoan(loan);
        g.setGuarantorType(req.guarantorType() != null ? req.guarantorType() : Guarantor.GuarantorType.EXTERNAL);
        g.setCustomerId(req.customerId());
        g.setFirstName(req.firstName());
        g.setLastName(req.lastName());
        g.setEmail(req.email());
        g.setMobileNumber(req.mobileNumber());
        g.setAddressLine1(req.addressLine1());
        g.setAddressLine2(req.addressLine2());
        g.setCity(req.city());
        g.setCountry(req.country());
        Guarantor saved = guarantorRepository.save(g);
        auditLogService.log("Guarantor", saved.getId().toString(), "CREATE", null, auditOf(saved));
        return saved;
    }

    @Transactional
    public void deleteGuarantor(UUID loanId, UUID guarantorId) {
        Guarantor g = guarantorRepository.findById(guarantorId)
            .orElseThrow(() -> CbaException.notFound("Guarantor", guarantorId));
        guarantorRepository.delete(g);
        auditLogService.log("Guarantor", guarantorId.toString(), "DELETE");
    }

    // ── Collaterals ───────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Page<Collateral> listCollaterals(UUID loanId, Pageable p) {
        findLoan(loanId);
        return collateralRepository.findByLoanId(loanId, p);
    }

    @Transactional
    public Collateral createCollateral(UUID loanId, CreateCollateralRequest req) {
        Loan loan = findLoan(loanId);
        Collateral c = new Collateral();
        c.setLoan(loan);
        c.setCollateralTypeCodeValueId(req.collateralTypeCodeValueId());
        c.setValue(req.value());
        c.setDescription(req.description());
        // A collateral's value is compared with the exposure it secures: by default, the loan's currency.
        c.setCurrencyCode(req.currencyCode() != null && !req.currencyCode().isBlank()
                ? com.cba.common.money.CurrencyCodes.require(req.currencyCode(), "currencyCode")
                : LoanGlPosting.currency(loan));
        Collateral saved = collateralRepository.save(c);
        auditLogService.log("Collateral", saved.getId().toString(), "CREATE", null, auditOf(saved));
        return saved;
    }

    @Transactional
    public void deleteCollateral(UUID loanId, UUID collateralId) {
        Collateral c = collateralRepository.findById(collateralId)
            .orElseThrow(() -> CbaException.notFound("Collateral", collateralId));
        collateralRepository.delete(c);
        auditLogService.log("Collateral", collateralId.toString(), "DELETE");
    }

    // ── Loan Reschedule ───────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Page<LoanRescheduleRequest> listReschedules(UUID loanId, Pageable p) {
        findLoan(loanId);
        return rescheduleRepository.findByLoanId(loanId, p);
    }

    @Transactional
    public LoanRescheduleRequest createReschedule(UUID loanId, RescheduleRequest req) {
        Loan loan = openLoan(loanId, "be rescheduled");
        LoanRescheduleRequest r = new LoanRescheduleRequest();
        r.setLoan(loan);
        r.setRescheduleFromInstallment(req.rescheduleFromInstallment());
        r.setNewInterestRate(req.newInterestRate());
        r.setAdjustRepaymentDate(req.adjustRepaymentDate());
        r.setGraceOnPrincipal(req.graceOnPrincipal());
        r.setGraceOnInterest(req.graceOnInterest());
        r.setExtraTerms(req.extraTerms());
        r.setRecalculateInterest(req.recalculateInterest());
        r.setComment(req.comment());
        r.setRequestedOnDate(BankTime.today());
        LoanRescheduleRequest saved = rescheduleRepository.save(r);
        auditLogService.log("LoanReschedule", saved.getId().toString(), "CREATE", null, auditOf(saved));
        return saved;
    }

    /** Records the approval only: the schedule is not changed yet (that comes with PR 2e). */
    @Transactional
    public LoanRescheduleRequest approveReschedule(UUID id) {
        LoanRescheduleRequest r = rescheduleRepository.findById(id)
            .orElseThrow(() -> CbaException.notFound("LoanReschedule", id));
        requirePending(r.getStatus() == LoanRescheduleRequest.Status.PENDING, "Reschedule", id, r.getStatus());
        requireOpen(r.getLoan(), "be rescheduled");
        r.setStatus(LoanRescheduleRequest.Status.APPROVED);
        r.setApprovedOnDate(BankTime.today());
        LoanRescheduleRequest saved = rescheduleRepository.save(r);
        logDecision("LoanReschedule", saved.getId(), saved.getLoan(), "APPROVE", saved.getStatus().name());
        return saved;
    }

    @Transactional
    public LoanRescheduleRequest rejectReschedule(UUID id) {
        LoanRescheduleRequest r = rescheduleRepository.findById(id)
            .orElseThrow(() -> CbaException.notFound("LoanReschedule", id));
        requirePending(r.getStatus() == LoanRescheduleRequest.Status.PENDING, "Reschedule", id, r.getStatus());
        r.setStatus(LoanRescheduleRequest.Status.REJECTED);
        LoanRescheduleRequest saved = rescheduleRepository.save(r);
        logDecision("LoanReschedule", saved.getId(), saved.getLoan(), "REJECT", saved.getStatus().name());
        return saved;
    }

    // ── Re-aging (Fineract 1.14.0) ────────────────────────────────────

    @Transactional(readOnly = true)
    public Page<LoanReagingRequest> listReaging(UUID loanId, Pageable p) {
        findLoan(loanId);
        return reagingRepository.findByLoanId(loanId, p);
    }

    @Transactional
    public LoanReagingRequest createReaging(UUID loanId, ReagingRequest req) {
        Loan loan = openLoan(loanId, "be re-aged");
        LoanReagingRequest r = new LoanReagingRequest();
        r.setLoan(loan);
        r.setFrequencyNumber(req.frequencyNumber());
        r.setFrequencyType(req.frequencyType());
        r.setStartDate(req.startDate());
        r.setNumberOfInstallments(req.numberOfInstallments());
        r.setPreview(req.preview());
        r.setRequestedOnDate(BankTime.today());
        LoanReagingRequest saved = reagingRepository.save(r);
        auditLogService.log("LoanReaging", saved.getId().toString(), "CREATE", null, auditOf(saved));
        return saved;
    }

    /** Records the approval only: the schedule is not changed yet (that comes with PR 2e). */
    @Transactional
    public LoanReagingRequest approveReaging(UUID loanId, UUID id) {
        LoanReagingRequest r = reagingRepository.findById(id)
            .filter(x -> x.getLoan().getId().equals(loanId))
            .orElseThrow(() -> CbaException.notFound("LoanReaging", id));
        requirePending(r.getStatus() == LoanReagingRequest.Status.PENDING, "Re-aging", id, r.getStatus());
        requireOpen(r.getLoan(), "be re-aged");
        r.setStatus(LoanReagingRequest.Status.APPROVED);
        r.setApprovedOnDate(BankTime.today());
        LoanReagingRequest saved = reagingRepository.save(r);
        logDecision("LoanReaging", saved.getId(), saved.getLoan(), "APPROVE", saved.getStatus().name());
        return saved;
    }

    // ── Re-amortization (Fineract 1.14.0) ────────────────────────────

    @Transactional(readOnly = true)
    public Page<LoanReamortizationRequest> listReamortization(UUID loanId, Pageable p) {
        findLoan(loanId);
        return reamortizationRepository.findByLoanId(loanId, p);
    }

    @Transactional
    public LoanReamortizationRequest createReamortization(UUID loanId, ReamortizationRequest req) {
        Loan loan = openLoan(loanId, "be re-amortised");
        LoanReamortizationRequest r = new LoanReamortizationRequest();
        r.setLoan(loan);
        r.setComment(req.comment());
        r.setRequestedOnDate(BankTime.today());
        LoanReamortizationRequest saved = reamortizationRepository.save(r);
        auditLogService.log("LoanReamortization", saved.getId().toString(), "CREATE", null, auditOf(saved));
        return saved;
    }

    /** Records the approval only: the schedule is not changed yet (that comes with PR 2e). */
    @Transactional
    public LoanReamortizationRequest approveReamortization(UUID loanId, UUID id) {
        LoanReamortizationRequest r = reamortizationRepository.findById(id)
            .filter(x -> x.getLoan().getId().equals(loanId))
            .orElseThrow(() -> CbaException.notFound("LoanReamortization", id));
        requirePending(r.getStatus() == LoanReamortizationRequest.Status.PENDING, "Re-amortisation", id, r.getStatus());
        requireOpen(r.getLoan(), "be re-amortised");
        r.setStatus(LoanReamortizationRequest.Status.APPROVED);
        r.setApprovedOnDate(BankTime.today());
        LoanReamortizationRequest saved = reamortizationRepository.save(r);
        logDecision("LoanReamortization", saved.getId(), saved.getLoan(), "APPROVE", saved.getStatus().name());
        return saved;
    }

    // ── Helpers ───────────────────────────────────────────────────────

    private Loan findLoan(UUID loanId) {
        return loanRepository.findById(loanId)
            .orElseThrow(() -> CbaException.notFound("Loan", loanId));
    }

    private Loan openLoan(UUID loanId, String action) {
        Loan loan = findLoan(loanId);
        requireOpen(loan, action);
        return loan;
    }

    private static void requireOpen(Loan loan, String action) {
        if (loan.getStatus() != LoanStatus.ACTIVE && loan.getStatus() != LoanStatus.IN_ARREARS) {
            throw CbaException.badRequest("INVALID_LOAN_STATE",
                "Only ACTIVE or IN_ARREARS loans can " + action + "; loan " + loan.getLoanAccountNumber()
                    + " is " + loan.getStatus());
        }
    }

    private static void requirePending(boolean pending, String what, UUID id, Enum<?> status) {
        if (!pending) {
            throw CbaException.badRequest("EXTENSION_REQUEST_NOT_PENDING",
                what + " request " + id + " is " + status + "; only a PENDING request can be decided");
        }
    }

    private void logDecision(String entity, UUID id, Loan loan, String action, String status) {
        auditLogService.log(entity, id.toString(), action, AuditValues.text("PENDING"),
            AuditValues.of("status", status, "loanId", loan.getId().toString(),
                "note", "Decision recorded; the repayment schedule is unchanged"));
    }

    // ── Audit values: facts only, never the entity (audit_log is append-only) ──

    private static AuditValues auditOf(Collateral e) {
        return AuditValues.builder()
                .put("loanId", e.getLoan() == null ? null : e.getLoan().getId())
                .put("collateralTypeCodeValueId", e.getCollateralTypeCodeValueId())
                .put("value", e.getValue())
                .put("currencyCode", e.getCurrencyCode())
                .build();
    }

    private static AuditValues auditOf(Guarantor e) {
        return AuditValues.builder()
                .put("loanId", e.getLoan() == null ? null : e.getLoan().getId())
                .put("guarantorType", e.getGuarantorType())
                .put("customerId", e.getCustomerId())
                .put("country", e.getCountry())
                .put("active", e.isActive())
                .put("changed", AuditValues.changedFields("firstName", null, e.getFirstName(), "lastName", null, e.getLastName(), "email", null, e.getEmail(), "mobileNumber", null, e.getMobileNumber(), "addressLine1", null, e.getAddressLine1(), "addressLine2", null, e.getAddressLine2(), "city", null, e.getCity()))
                .build();
    }

    private static AuditValues auditOf(LoanReagingRequest e) {
        return AuditValues.builder()
                .put("loanId", e.getLoan() == null ? null : e.getLoan().getId())
                .put("frequencyNumber", e.getFrequencyNumber())
                .put("frequencyType", e.getFrequencyType())
                .put("startDate", e.getStartDate())
                .put("numberOfInstallments", e.getNumberOfInstallments())
                .put("preview", e.isPreview())
                .put("status", e.getStatus())
                .put("requestedOnDate", e.getRequestedOnDate())
                .put("approvedOnDate", e.getApprovedOnDate())
                .build();
    }

    private static AuditValues auditOf(LoanReamortizationRequest e) {
        return AuditValues.builder()
                .put("loanId", e.getLoan() == null ? null : e.getLoan().getId())
                .put("status", e.getStatus())
                .put("requestedOnDate", e.getRequestedOnDate())
                .put("approvedOnDate", e.getApprovedOnDate())
                // Free text, kept on the request row (erasable) — the log records only that it was given.
                .put("changed", AuditValues.changedFields("comment", null, e.getComment()))
                .build();
    }

    private static AuditValues auditOf(LoanRescheduleRequest e) {
        return AuditValues.builder()
                .put("loanId", e.getLoan() == null ? null : e.getLoan().getId())
                .put("rescheduleFromInstallment", e.getRescheduleFromInstallment())
                .put("newInterestRate", e.getNewInterestRate())
                .put("adjustRepaymentDate", e.getAdjustRepaymentDate())
                .put("graceOnPrincipal", e.getGraceOnPrincipal())
                .put("graceOnInterest", e.getGraceOnInterest())
                .put("extraTerms", e.getExtraTerms())
                .put("recalculateInterest", e.isRecalculateInterest())
                // Free text, kept on the request row (erasable) — the log records only that it was given.
                .put("changed", AuditValues.changedFields("comment", null, e.getComment()))
                .put("status", e.getStatus())
                .put("requestedOnDate", e.getRequestedOnDate())
                .put("approvedOnDate", e.getApprovedOnDate())
                .put("submittedByUserId", e.getSubmittedByUserId())
                .put("approvedByUserId", e.getApprovedByUserId())
                .build();
    }
}
