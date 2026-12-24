package com.cba.accounting;

import com.cba.common.response.ApiResponse;
import com.cba.office.OfficeRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@Tag(name = "GL Accounting", description = "Chart of accounts, journal entries, financial activity mappings, GL closures")
public class GlAccountingController {

    private final GlAccountingService glService;
    private final OpeningBalanceService openingBalanceService;
    private final GlAccountService glAccountService;
    private final FinancialActivityAccountService financialActivityAccountService;
    private final JournalEntryRepository journalEntryRepository;
    private final OfficeRepository officeRepository;

    // ── Chart of Accounts ─────────────────────────────────────────────────────

    @GetMapping("/api/v1/glaccounts")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "List GL accounts by code",
            description = "Enabled accounts only unless includeDisabled=true; usage=DETAIL|HEADER filters.")
    public ResponseEntity<ApiResponse<List<GlAccountResponse>>> listAccounts(
            @RequestParam(defaultValue = "false") boolean includeDisabled,
            @RequestParam(required = false) GlAccount.Usage usage) {
        return ResponseEntity.ok(ApiResponse.ok(glAccountService.list(includeDisabled, usage)));
    }

    @GetMapping("/api/v1/glaccounts/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Get a GL account")
    public ResponseEntity<ApiResponse<GlAccountResponse>> getAccount(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.ok(glAccountService.get(id)));
    }

    @PostMapping("/api/v1/glaccounts")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Open a GL account",
            description = "The code is unique (409 GL_CODE_EXISTS); a parent is a header account of the same type "
                    + "(400 INVALID_PARENT).")
    public ResponseEntity<ApiResponse<GlAccountResponse>> createAccount(@Valid @RequestBody GlAccountRequest req) {
        return ResponseEntity.status(org.springframework.http.HttpStatus.CREATED)
                .body(ApiResponse.ok(glAccountService.create(req)));
    }

    @PutMapping("/api/v1/glaccounts/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Edit a GL account",
            description = "An account with journal lines keeps its type and usage (409 GL_ACCOUNT_HAS_POSTINGS, IAS 1 "
                    + "§29–30); a parent account keeps them while it has children (409 GL_ACCOUNT_HAS_CHILDREN).")
    public ResponseEntity<ApiResponse<GlAccountResponse>> updateAccount(@PathVariable UUID id,
                                                                         @Valid @RequestBody GlAccountRequest req) {
        return ResponseEntity.ok(ApiResponse.ok(glAccountService.update(id, req)));
    }

    @PostMapping("/api/v1/glaccounts/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Enable or disable a GL account (?command=enable|disable)",
            description = "Disable is refused while the account has a balance (409 GL_ACCOUNT_HAS_BALANCE) or a "
                    + "financial activity, product, charge, rule or provisioning band points at it "
                    + "(409 GL_ACCOUNT_IN_USE): postings refuse a disabled account.")
    public ResponseEntity<ApiResponse<GlAccountResponse>> commandAccount(@PathVariable UUID id,
                                                                          @RequestParam String command) {
        return ResponseEntity.ok(ApiResponse.ok(glAccountService.command(id, command)));
    }

    // ── Journal Entries ───────────────────────────────────────────────────────

    @PostMapping("/api/v1/journalentries")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Post a manual journal: any number of debit and credit lines, balanced, in one currency")
    public ResponseEntity<ApiResponse<List<JournalEntryResponse>>> postManualEntries(
            @Valid @RequestBody ManualJournalRequest req) {
        return ResponseEntity.ok(ApiResponse.ok(
                glService.postManualEntries(req).stream().map(JournalEntryResponse::from).toList()));
    }

    @GetMapping("/api/v1/journalentries")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "List journal entries for a date range")
    public ResponseEntity<ApiResponse<List<JournalEntryResponse>>> listEntries(
            @RequestParam LocalDate from,
            @RequestParam LocalDate to) {
        return ResponseEntity.ok(ApiResponse.ok(
                journalEntryRepository.findByTransactionDateBetween(from, to,
                        org.springframework.data.domain.PageRequest.of(0, 1000)).getContent()
                        .stream().map(JournalEntryResponse::from).toList()));
    }

    @PostMapping("/api/v1/journalentries/{id}/reverse")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Reverse the whole manual journal the entry belongs to; sub-ledger journals are reversed at their source")
    public ResponseEntity<ApiResponse<JournalReversalResponse>> reverseEntry(@PathVariable UUID id) {
        GlAccountingService.JournalReversal r = glService.reverseJournalEntry(id);
        return ResponseEntity.ok(ApiResponse.ok(new JournalReversalResponse(r.reversedTransactionId(),
                r.reversalTransactionId(), r.lines().stream().map(JournalEntryResponse::from).toList())));
    }

    /** The reversed journal's id, the new reversal journal's id, and the reversal's lines. */
    record JournalReversalResponse(String reversedTransactionId, String reversalTransactionId,
                                   List<JournalEntryResponse> lines) {}

    // ── GL Closures ───────────────────────────────────────────────────────────

    @PostMapping("/api/v1/glclosures")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Close the GL for a given date and office")
    public ResponseEntity<ApiResponse<GlClosureResponse>> createClosure(
            @RequestParam UUID officeId,
            @RequestParam LocalDate closingDate,
            @RequestParam(required = false) String comments) {
        return ResponseEntity.ok(ApiResponse.ok(GlClosureResponse.from(
                glService.createClosure(officeId, closingDate, comments, officeRepository))));
    }

    @GetMapping("/api/v1/glclosures")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "List GL closures for an office")
    public ResponseEntity<ApiResponse<List<GlClosureResponse>>> listClosures(@RequestParam UUID officeId) {
        return ResponseEntity.ok(ApiResponse.ok(glService.listClosures(officeId)));
    }

    // ── Trial Balance ─────────────────────────────────────────────────────────

    @GetMapping("/api/v1/accounting/trial-balance")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Generate a trial balance for a date range")
    public ResponseEntity<ApiResponse<GlAccountingService.TrialBalanceResponse>> getTrialBalance(
            @RequestParam LocalDate fromDate,
            @RequestParam LocalDate toDate) {
        return ResponseEntity.ok(ApiResponse.ok(glService.getTrialBalance(fromDate, toDate)));
    }

    // ── Opening balances (one-time migration journal) ─────────────────────────

    @GetMapping("/api/v1/journalentries/opening-balances")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Preview the opening-balance journal; after posting, the GL vs customer-balance "
            + "reconciliation and the migration clearing balance (must be zero)")
    public ResponseEntity<ApiResponse<OpeningBalanceService.OpeningBalances>> previewOpeningBalances(
            @RequestParam(defaultValue = "DEPOSITS") OpeningBalanceService.Scope scope) {
        return ResponseEntity.ok(ApiResponse.ok(openingBalanceService.preview(scope)));
    }

    @PostMapping("/api/v1/journalentries/opening-balances")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Post the one-time opening-balance journal against the migration clearing account",
            description = "Once per scope: DEPOSITS (savings control, overdraft portfolio) or LOANS (portfolio, "
                    + "interest and fees receivable, deferred fees, suspense, loss allowance, modification discount). "
                    + "Before LOANS, migrated loans must carry their accrued interest and interest_accrued_through.")
    public ResponseEntity<ApiResponse<OpeningBalanceService.OpeningBalances>> postOpeningBalances(
            @RequestParam(defaultValue = "DEPOSITS") OpeningBalanceService.Scope scope) {
        return ResponseEntity.ok(ApiResponse.ok(openingBalanceService.post(scope)));
    }

    // ── Financial Activity Accounts ───────────────────────────────────────────

    record FinancialActivityRequest(
        FinancialActivityAccount.FinancialActivity financialActivity,
        UUID glAccountId) {}

    @GetMapping("/api/v1/financialactivityaccounts")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "List all financial activity → GL account mappings")
    public ResponseEntity<ApiResponse<List<FinancialActivityAccountResponse>>> listActivityAccounts() {
        return ResponseEntity.ok(ApiResponse.ok(financialActivityAccountService.list()));
    }

    @GetMapping("/api/v1/financialactivityaccounts/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Get a single financial activity mapping")
    public ResponseEntity<ApiResponse<FinancialActivityAccountResponse>> getActivityAccount(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.ok(financialActivityAccountService.get(id)));
    }

    @PostMapping("/api/v1/financialactivityaccounts")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Map a financial activity to a GL account")
    public ResponseEntity<ApiResponse<FinancialActivityAccountResponse>> createActivityAccount(
            @RequestBody FinancialActivityRequest req) {
        return ResponseEntity.ok(ApiResponse.ok(
                financialActivityAccountService.create(req.financialActivity(), req.glAccountId())));
    }

    @PutMapping("/api/v1/financialactivityaccounts/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Update the GL account linked to a financial activity")
    public ResponseEntity<ApiResponse<FinancialActivityAccountResponse>> updateActivityAccount(
            @PathVariable UUID id, @RequestBody FinancialActivityRequest req) {
        return ResponseEntity.ok(ApiResponse.ok(
                financialActivityAccountService.update(id, req.financialActivity(), req.glAccountId())));
    }

    @DeleteMapping("/api/v1/financialactivityaccounts/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Delete a financial activity mapping")
    public ResponseEntity<ApiResponse<Void>> deleteActivityAccount(@PathVariable UUID id) {
        financialActivityAccountService.delete(id);
        return ResponseEntity.ok(ApiResponse.ok(null));
    }
}
