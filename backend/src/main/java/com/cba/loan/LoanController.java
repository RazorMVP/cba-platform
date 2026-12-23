package com.cba.loan;

import com.cba.common.response.ApiResponse;
import com.cba.loan.dto.LoanApplicationRequest;
import com.cba.loan.dto.LoanRepaymentRequest;
import com.cba.loan.dto.LoanRepaymentResponse;
import com.cba.loan.dto.LoanResponse;
import com.cba.loan.dto.RepaymentScheduleResponse;
import com.cba.loan.dto.ForecloseRequest;
import com.cba.loan.dto.ForeclosureQuote;
import com.cba.loan.dto.RejectLoanRequest;
import com.cba.loan.dto.WaiveInterestRequest;
import com.cba.loan.dto.WriteOffRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/loans")
@RequiredArgsConstructor
@Tag(name = "Loans", description = "Loan origination, approval, disbursement, and repayment")
@SecurityRequirement(name = "oauth2")
public class LoanController {

    private final LoanService loanService;
    private final ScheduleRounding scheduleRounding;

    @PostMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Submit a loan application")
    public ResponseEntity<ApiResponse<LoanResponse>> applyForLoan(
            @Valid @RequestBody LoanApplicationRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.ok(loanService.applyForLoan(request)));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER') or (hasRole('CUSTOMER') and @customerAccess.isLoanBorrower(#id))")
    @Operation(summary = "Get loan details")
    public ResponseEntity<ApiResponse<LoanResponse>> getLoan(@PathVariable UUID id) {
        LoanResponse loan = loanService.getLoan(id);
        return ResponseEntity.ok(ApiResponse.ok(isStaff() ? loan : loan.forCustomer()));
    }

    /** ADMIN or TELLER: sees the bank's internal credit-risk figures; a customer does not. */
    private static boolean isStaff() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()) || "ROLE_TELLER".equals(a.getAuthority()));
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "List loans with pagination, optionally for one customer and/or in one status")
    public ResponseEntity<ApiResponse<Page<LoanResponse>>> listLoans(
            @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) LoanStatus status,
            @PageableDefault(size = 20, sort = "createdAt") Pageable pageable) {
        Page<LoanResponse> page = loanService.listLoans(customerId, status, pageable);
        return ResponseEntity.ok(ApiResponse.ok(page,
            ApiResponse.PageMeta.of(page.getNumber(), page.getSize(), page.getTotalElements())));
    }

    @PutMapping("/{id}/approve")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Approve a loan application")
    public ResponseEntity<ApiResponse<LoanResponse>> approveLoan(
            @PathVariable UUID id,
            @AuthenticationPrincipal Jwt jwt) {
        // No JWT under the dev auth bypass: record the approver as "system" instead of failing.
        String approvedBy = jwt != null ? jwt.getClaimAsString("preferred_username") : "system";
        return ResponseEntity.ok(ApiResponse.ok(loanService.approveLoan(id, approvedBy)));
    }

    @PutMapping("/{id}/reject")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Reject a loan application (SUBMITTED, UNDER_REVIEW or APPROVED; nothing is posted)")
    public ResponseEntity<ApiResponse<LoanResponse>> rejectLoan(
            @PathVariable UUID id,
            @Valid @RequestBody RejectLoanRequest request) {
        return ResponseEntity.ok(ApiResponse.ok(loanService.rejectLoan(id, request.reason())));
    }

    @PutMapping("/{id}/disburse")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Disburse an approved loan to the linked account",
               description = "Credits the linked account and posts DR loan portfolio / CR savings control. "
                       + "400 CURRENCY_MISMATCH when the account is not in the loan product's currency.")
    public ResponseEntity<ApiResponse<LoanResponse>> disburseLoan(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.ok(loanService.disburseLoan(id)));
    }

    @GetMapping("/{id}/foreclosure-quote")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Amount needed to settle the loan on a date",
               description = "Outstanding principal, plus interest and scheduled fees on instalments due by the "
                       + "date, plus recognised unpaid charges. Interest on later instalments is not charged.")
    public ResponseEntity<ApiResponse<ForeclosureQuote>> getForeclosureQuote(
            @PathVariable UUID id,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return ResponseEntity.ok(ApiResponse.ok(loanService.getForeclosureQuote(id, date)));
    }

    @GetMapping("/{id}/repayment-schedule")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER') or (hasRole('CUSTOMER') and @customerAccess.isLoanBorrower(#id))")
    @Operation(summary = "Get the full amortization / repayment schedule")
    public ResponseEntity<ApiResponse<List<RepaymentScheduleResponse>>> getRepaymentSchedule(
            @PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.ok(loanService.getRepaymentSchedule(id)));
    }

    @PostMapping("/{id}/repayments")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Record a loan repayment (fees → interest → principal allocation)",
               description = "paymentMethod ACCOUNT (default: linked account, or sourceAccountId) or CASH "
                       + "(tellerSessionId required; recorded in the till). Posts DR source / CR loan portfolio, "
                       + "interest receivable and fees receivable. 400 REPAYMENT_EXCEEDS_OUTSTANDING if the amount "
                       + "is more than the schedule still owes.")
    public ResponseEntity<ApiResponse<LoanRepaymentResponse>> makeRepayment(
            @PathVariable UUID id,
            @Valid @RequestBody LoanRepaymentRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(loanService.makeRepayment(id, request)));
    }

    @PostMapping("/{id}/write-off")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Write off an unrecoverable loan (terminal state)")
    public ResponseEntity<ApiResponse<LoanResponse>> writeOffLoan(
            @PathVariable UUID id,
            @Valid @RequestBody WriteOffRequest request) {
        return ResponseEntity.ok(ApiResponse.ok(loanService.writeOffLoan(id, request)));
    }

    @PostMapping("/{id}/undo-write-off")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Reverse a write-off — restores loan to IN_ARREARS with outstanding balance from schedule")
    public ResponseEntity<ApiResponse<LoanResponse>> undoWriteOff(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.ok(loanService.undoWriteOff(id)));
    }

    @PostMapping("/schedule-rounding")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Make every running loan's unpaid instalments whole minor units (L.1, run once after deploy)",
            description = "Schedules built before L.1 hold instalments to 4 decimal places, which no cash or account "
                    + "payment can settle. For each ACTIVE / IN_ARREARS / WRITTEN_OFF loan the cumulative unpaid total "
                    + "is rounded HALF_EVEN and each instalment's difference (under one minor unit) goes to its interest; "
                    + "principal never changes. Interest already accrued above the new figure is taken back (DR interest "
                    + "income, or DR suspense for a non-performing loan / CR interest receivable); written-off loans get "
                    + "no journal. dryRun=true (the default) reports and writes nothing. One transaction per loan; a loan "
                    + "already whole is unchanged, so a second run is a no-op. 409 ROUNDING_RUNNING while another run "
                    + "holds the lock.")
    public ResponseEntity<ApiResponse<ScheduleRounding.Report>> roundSchedules(
            @RequestParam(defaultValue = "true") boolean dryRun) {
        return ResponseEntity.ok(ApiResponse.ok(scheduleRounding.run(dryRun)));
    }

    @PostMapping("/{id}/waive-interest")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Waive interest on an open loan (scope ACCRUED, or ALL = accrued and future)",
            description = "Accrued unpaid interest is derecognised (IFRS 9 §3.2.3): DR suspense for the part held "
                    + "there, DR loan modification and waiver losses for the rest, CR interest receivable. With "
                    + "scope ALL, future interest leaves the schedule (§5.4.3): its present value at the original "
                    + "effective rate is a loss against the loan modification discount, which unwinds into interest "
                    + "income over the remaining term (none on a non-performing loan). ECL is then remeasured.")
    public ResponseEntity<ApiResponse<LoanResponse>> waiveInterest(
            @PathVariable UUID id,
            @Valid @RequestBody WaiveInterestRequest request) {
        return ResponseEntity.ok(ApiResponse.ok(loanService.waiveInterest(id, request)));
    }

    @PostMapping("/{id}/foreclose")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Foreclose (settle early) a loan",
               description = "Collects the foreclosure quote for foreclosureDate from paymentMethod ACCOUNT "
                       + "(default) or CASH (tellerSessionId), clears the loan's assets and cancels interest on "
                       + "instalments not yet due. Status becomes FORECLOSED.")
    public ResponseEntity<ApiResponse<LoanResponse>> forecloseLoan(
            @PathVariable UUID id,
            @Valid @RequestBody ForecloseRequest request) {
        return ResponseEntity.ok(ApiResponse.ok(loanService.forecloseLoan(id, request)));
    }
}
