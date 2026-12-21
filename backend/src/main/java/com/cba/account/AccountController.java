package com.cba.account;

import com.cba.account.dto.AccountHoldRequest;
import com.cba.account.dto.AccountHoldResponse;
import com.cba.account.dto.AccountResponse;
import com.cba.account.dto.CardCaptureRequest;
import com.cba.account.dto.CardDebitRequest;
import com.cba.account.dto.CardFunds;
import com.cba.account.dto.CardHoldRequest;
import com.cba.account.dto.CardHoldResult;
import com.cba.account.dto.CardReleaseRequest;
import com.cba.account.dto.OpenAccountRequest;
import com.cba.account.dto.TransactionResponse;
import com.cba.common.response.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/accounts")
@RequiredArgsConstructor
@Tag(name = "Accounts", description = "Account management and transaction operations")
@SecurityRequirement(name = "oauth2")
public class AccountController {

    private final AccountService accountService;
    private final com.cba.account.term.TermDepositService termDepositService;
    private final com.cba.account.term.TermPreclosureService termPreclosureService;

    /**
     * Body of {@code POST /accounts/{id}?command=}: {@code activate} of a term deposit takes exactly one of
     * {@code fundingAccountId} / {@code tellerSessionId}; {@code payInstalment} (recurring deposit) takes the same and
     * optionally {@code amount} (default one instalment); {@code prematureClose} takes {@code reason} and optionally
     * {@code targetAccountId}. Other commands take no body.
     */
    public record AccountCommandRequest(UUID fundingAccountId, UUID tellerSessionId, UUID targetAccountId, String reason,
                                        BigDecimal amount) {}

    @GetMapping("/template")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Get available deposit products and account types for opening a new account")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getOpenAccountTemplate() {
        return ResponseEntity.ok(ApiResponse.ok(accountService.getOpenAccountTemplate()));
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Open a new account for a customer")
    public ResponseEntity<ApiResponse<AccountResponse>> openAccount(
            @Valid @RequestBody OpenAccountRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.ok(accountService.openAccount(request)));
    }

    /**
     * What a card authorization may spend — card-service's debit-card balance check, with its
     * service token (Keycloak client cba-card-service, realm role CARD_SERVICE). No PII.
     */
    @GetMapping("/{id}/balance")
    @PreAuthorize("hasRole('CARD_SERVICE') or hasAnyRole('ADMIN','TELLER')")
    @Operation(summary = "Spendable balance for a card authorization (card-service)",
               description = "availableBalance = balance − active holds − minimum balance (or + overdraft limit), "
                       + "major units of currencyCode; 0 with debitAllowed=false and a reason "
                       + "(ACCOUNT_NOT_ACTIVE | ACCOUNT_IN_LOCKIN_PERIOD) when the account can't be debited.")
    public ResponseEntity<ApiResponse<CardFunds>> getCardFunds(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.ok(accountService.cardFunds(id)));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER') or (hasRole('CUSTOMER') and @customerAccess.isAccountOwner(#id))")
    @Operation(summary = "Get account details")
    public ResponseEntity<ApiResponse<AccountResponse>> getAccount(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.ok(accountService.getAccount(id)));
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "List accounts — all, or one customer's, optionally of one account type — "
            + "or retrieve the open-account template when ?template=true")
    public ResponseEntity<?> getCustomerAccounts(
            @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) AccountType accountType,
            @RequestParam(required = false, defaultValue = "false") boolean template,
            @PageableDefault(size = 20) Pageable pageable) {
        if (template) {
            return ResponseEntity.ok(ApiResponse.ok(accountService.getOpenAccountTemplate()));
        }
        Page<AccountResponse> page = accountService.listAccounts(customerId, accountType, pageable);
        return ResponseEntity.ok(ApiResponse.ok(page,
            ApiResponse.PageMeta.of(page.getNumber(), page.getSize(), page.getTotalElements())));
    }

    @PostMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Execute account lifecycle command (approve, activate, reject, reactivate, postInterest, payInstalment, prematureClose)")
    public ResponseEntity<ApiResponse<AccountResponse>> executeCommand(
            @PathVariable UUID id,
            @RequestParam String command,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(description =
                    "activate a term deposit: exactly one of fundingAccountId (the customer's own account, same currency) "
                    + "or tellerSessionId (cash at an open till). prematureClose: reason (required) and targetAccountId "
                    + "(optional — the customer's account the money goes to; without it the money stays in the deposit). "
                    + "payInstalment (recurring deposit): exactly one of fundingAccountId or tellerSessionId, and amount "
                    + "(optional, default one instalment; no more than the schedule still expects). "
                    + "Other commands take no body")
            @RequestBody(required = false) AccountCommandRequest body,
            org.springframework.security.core.Authentication auth) {
        String actor = auth != null ? auth.getName() : "system";
        AccountResponse response = switch (command.toLowerCase(Locale.ROOT)) {
            case "approve"      -> accountService.approveAccount(id);
            case "activate"     -> termDepositService.activate(id, body == null ? null
                    : new com.cba.account.term.TermDepositService.ActivateRequest(body.fundingAccountId(), body.tellerSessionId()), actor);
            case "payinstalment" -> termDepositService.payInstalment(id, body == null ? null
                    : new com.cba.account.term.TermDepositService.PayInstalmentRequest(body.amount(), body.fundingAccountId(),
                            body.tellerSessionId()), actor);
            case "prematureclose" -> termPreclosureService.preclose(id, body == null ? null
                    : new com.cba.account.term.TermPreclosureService.PrecloseRequest(body.targetAccountId(), body.reason()), actor);
            case "reject"       -> accountService.rejectAccount(id);
            case "reactivate"   -> accountService.reactivateAccount(id);
            case "postinterest" -> accountService.postInterest(id);
            default             -> throw com.cba.common.exception.CbaException.badRequest(
                                       "UNKNOWN_COMMAND", "Unknown command: " + command);
        };
        return ResponseEntity.ok(ApiResponse.ok(response));
    }

    @GetMapping("/{id}/term/preclosure-quote")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER') or (hasRole('CUSTOMER') and @customerAccess.isAccountOwner(#id))")
    @Operation(summary = "What closing a term deposit early would pay on a date (default today); nothing is posted")
    public ResponseEntity<ApiResponse<com.cba.account.term.TermPreclosureService.PreclosureQuote>> preclosureQuote(
            @PathVariable UUID id,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(
                    iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate date) {
        return ResponseEntity.ok(ApiResponse.ok(termPreclosureService.quote(id, date)));
    }

    @GetMapping("/{id}/term/schedule")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER') or (hasRole('CUSTOMER') and @customerAccess.isAccountOwner(#id))")
    @Operation(summary = "A recurring deposit's instalments: due date, amount, paid and status (PAID, PARTLY_PAID, "
            + "MISSED, DUE, UPCOMING — derived from the total paid in, oldest first)")
    public ResponseEntity<ApiResponse<com.cba.account.term.RecurringDeposits.Schedule>> instalmentSchedule(
            @PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.ok(termDepositService.schedule(id)));
    }

    @PutMapping("/{id}/term/maturity-instruction")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Change a term deposit's maturity instruction (up to the day before maturity)")
    public ResponseEntity<ApiResponse<AccountResponse>> changeMaturityInstruction(
            @PathVariable UUID id,
            @RequestBody com.cba.account.term.TermDepositService.MaturityInstructionRequest body,
            org.springframework.security.core.Authentication auth) {
        String actor = auth != null ? auth.getName() : "system";
        return ResponseEntity.ok(ApiResponse.ok(termDepositService.changeMaturityInstruction(id, body, actor)));
    }

    @PutMapping("/{id}/status")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Change account status (ACTIVE, FROZEN, DORMANT, CLOSED)")
    public ResponseEntity<ApiResponse<AccountResponse>> updateStatus(
            @PathVariable UUID id,
            @RequestParam AccountStatus status) {
        return ResponseEntity.ok(ApiResponse.ok(accountService.updateStatus(id, status)));
    }

    @PostMapping("/{id}/deposit")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Deposit funds into an account (teller operation)")
    public ResponseEntity<ApiResponse<TransactionResponse>> deposit(
            @PathVariable UUID id,
            @RequestParam BigDecimal amount,
            @RequestParam(required = false) String description,
            @AuthenticationPrincipal Jwt jwt) {
        String actor = jwt.getClaimAsString("preferred_username");
        return ResponseEntity.ok(ApiResponse.ok(
            accountService.deposit(id, amount, description, actor)));
    }

    @PostMapping("/{id}/withdraw")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Withdraw funds from an account (teller operation)")
    public ResponseEntity<ApiResponse<TransactionResponse>> withdraw(
            @PathVariable UUID id,
            @RequestParam BigDecimal amount,
            @RequestParam(required = false) String description,
            @AuthenticationPrincipal Jwt jwt) {
        String actor = jwt.getClaimAsString("preferred_username");
        return ResponseEntity.ok(ApiResponse.ok(
            accountService.withdraw(id, amount, description, actor)));
    }

    @GetMapping("/{id}/transactions")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER') or (hasRole('CUSTOMER') and @customerAccess.isAccountOwner(#id))")
    @Operation(summary = "Get paginated transaction history for an account; optionally filter by transactionType")
    public ResponseEntity<ApiResponse<Page<TransactionResponse>>> getTransactions(
            @PathVariable UUID id,
            @RequestParam(required = false) TransactionType transactionType,
            @PageableDefault(size = 20, sort = "transactionDate") Pageable pageable) {
        Page<TransactionResponse> page = transactionType != null
            ? accountService.getTransactionsByType(id, transactionType, pageable)
            : accountService.getTransactions(id, pageable);
        return ResponseEntity.ok(ApiResponse.ok(page,
            ApiResponse.PageMeta.of(page.getNumber(), page.getSize(), page.getTotalElements())));
    }

    @GetMapping("/{id}/statement")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER') or (hasRole('CUSTOMER') and @customerAccess.isAccountOwner(#id))")
    @Operation(summary = "Generate an account statement for a date range")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getStatement(
            @PathVariable UUID id,
            @RequestParam LocalDate from,
            @RequestParam LocalDate to,
            @PageableDefault(size = 500) Pageable pageable) {
        AccountResponse account = accountService.getAccount(id);
        Page<TransactionResponse> txns = accountService.getTransactionsByDateRange(id, from, to, pageable);
        BigDecimal totalDebits = txns.getContent().stream()
                .filter(t -> t.amount().compareTo(BigDecimal.ZERO) < 0)
                .map(t -> t.amount().abs())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalCredits = txns.getContent().stream()
                .filter(t -> t.amount().compareTo(BigDecimal.ZERO) > 0)
                .map(TransactionResponse::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        Map<String, Object> statement = Map.of(
                "accountNumber", account.accountNumber(),
                "accountType",   account.accountType(),
                "currency",      account.currencyCode(),
                "statementFrom", from,
                "statementTo",   to,
                "closingBalance", account.balance(),
                "totalCredits",  totalCredits,
                "totalDebits",   totalDebits,
                "transactionCount", txns.getTotalElements(),
                "transactions",  txns.getContent()
        );
        return ResponseEntity.ok(ApiResponse.ok(statement));
    }

    @GetMapping("/{id}/template")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER') or (hasRole('CUSTOMER') and @customerAccess.isAccountOwner(#id))")
    @Operation(summary = "Get the product configuration (interest rates, limits) applied to this account")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getAccountTemplate(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.ok(accountService.getAccountTemplate(id)));
    }

    // ── Hold endpoints ────────────────────────────────────────────────────────

    @GetMapping("/{id}/holds")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "List all holds on an account")
    public ResponseEntity<ApiResponse<java.util.List<AccountHoldResponse>>> getHolds(
            @PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.ok(accountService.getHolds(id)));
    }

    @PostMapping("/{id}/holds")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Place a funds hold on an account")
    public ResponseEntity<ApiResponse<AccountHoldResponse>> placeHold(
            @PathVariable UUID id,
            @Valid @RequestBody AccountHoldRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        String actor = jwt != null ? jwt.getClaimAsString("preferred_username") : "system";
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.ok(accountService.placeHold(id, request, actor)));
    }

    @GetMapping("/{id}/interest/calculate")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Preview the daily interest that would be posted to this account (dry-run)")
    public ResponseEntity<ApiResponse<Map<String, Object>>> calculateInterest(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.ok(accountService.calculateInterest(id)));
    }

    /**
     * Reserves a card authorization's amount — card-service, on every debit-card approval. Locks the
     * account, applies the withdrawal rules and places a hold atomically; idempotent on
     * {@code reference}. A decline is 200 with approved=false and a reason.
     */
    @PostMapping("/{id}/card-holds")
    @PreAuthorize("hasRole('CARD_SERVICE') or hasRole('ADMIN')")
    @Operation(summary = "Reserve funds for a card authorization (card-service)",
               description = "Atomic check-and-hold under the account's row lock. reasons: INSUFFICIENT_FUNDS, "
                       + "ACCOUNT_NOT_ACTIVE, ACCOUNT_IN_LOCKIN_PERIOD, CURRENCY_MISMATCH, HOLD_RELEASED (reference "
                       + "already used and released). The hold expires after card.hold-expiry-days (7).")
    public ResponseEntity<ApiResponse<CardHoldResult>> placeCardHold(
            @PathVariable UUID id,
            @Valid @RequestBody CardHoldRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok(ApiResponse.ok(accountService.placeCardHold(id, request, serviceActor(jwt))));
    }

    /** Releases a card authorization's hold (reversal). Idempotent. */
    @PostMapping("/{id}/card-holds/{reference}/release")
    @PreAuthorize("hasRole('CARD_SERVICE') or hasRole('ADMIN')")
    @Operation(summary = "Release a card authorization's hold (card-service reversal)",
               description = "Idempotent: an already released, expired or unknown hold is reported with approved=false "
                       + "(HOLD_NOT_ACTIVE / HOLD_NOT_FOUND). On a completed debit (CAPTURED) it refunds the body's amount: "
                       + "DR 2300 / CR deposit, with this refund's share of the debit's interchange and scheme fees (cumulative "
                       + "pro rata, so a full refund reverses them exactly). Any number of refunds up to what was captured, each "
                       + "keyed by reversalReference — the same key again is a repeat (refund.repeat=true, nothing posted); more "
                       + "than is left is AMOUNT_EXCEEDS_CAPTURED. The hold stays CAPTURED until fully refunded, then REFUNDED. "
                       + "The result's refund block is this refund; refundedAmount, interchangeReversed and schemeFeeReversed "
                       + "are running totals.")
    public ResponseEntity<ApiResponse<CardHoldResult>> releaseCardHold(
            @PathVariable UUID id,
            @PathVariable String reference,
            @Valid @RequestBody(required = false) CardReleaseRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok(ApiResponse.ok(accountService.releaseCardHold(id, reference, request, serviceActor(jwt))));
    }

    /** Clears a card authorization: debits the account against its hold and posts the journal. */
    @PostMapping("/{id}/card-holds/{reference}/capture")
    @PreAuthorize("hasRole('CARD_SERVICE') or hasRole('ADMIN')")
    @Operation(summary = "Clear a card authorization (card-service batch close)",
               description = "Debits the presented amount (at most the authorized one) and posts DR deposit / CR 2300 "
                       + "Card Scheme Settlement Payable. Optional interchangeAmount/interchangeDirection/schemeFeeAmount/"
                       + "scheme post in the same journal: EARNED DR 2300 / CR 4005, PAID DR 5007 / CR 2300, fees DR 5006 / "
                       + "CR 2300 (backlog 15b); the result returns what was posted. Idempotent on the same amount (a repeat "
                       + "returns the first figures). reasons: HOLD_NOT_FOUND, INVALID_CARD_FEES, "
                       + "HOLD_RELEASED, REFERENCE_CONFLICT, CURRENCY_MISMATCH, AMOUNT_EXCEEDS_HOLD; a late presentment "
                       + "(hold expired) is checked like a withdrawal: ACCOUNT_NOT_ACTIVE, ACCOUNT_IN_LOCKIN_PERIOD, "
                       + "INSUFFICIENT_FUNDS. Never force-posted.")
    public ResponseEntity<ApiResponse<CardHoldResult>> captureCardHold(
            @PathVariable UUID id,
            @PathVariable String reference,
            @Valid @RequestBody CardCaptureRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok(ApiResponse.ok(accountService.captureCardHold(id, reference, request, serviceActor(jwt))));
    }

    /** A single-message card transaction (0200, e.g. ATM cash): debits now and posts the journal. */
    @PostMapping("/{id}/card-debits")
    @PreAuthorize("hasRole('CARD_SERVICE') or hasRole('ADMIN')")
    @Operation(summary = "Debit a single-message card transaction (card-service 0200)",
               description = "Withdrawal rules under the account's row lock, then debit + DR deposit / CR 2300, in one "
                       + "transaction; idempotent on reference. Reversed through …/card-holds/{reference}/release (a refund). "
                       + "Optional interchange and scheme fees post in the same journal, as on capture. "
                       + "reasons: INSUFFICIENT_FUNDS, ACCOUNT_NOT_ACTIVE, ACCOUNT_IN_LOCKIN_PERIOD, CURRENCY_MISMATCH, INVALID_CARD_FEES, "
                       + "REFERENCE_CONFLICT, HOLD_RELEASED (already refunded).")
    public ResponseEntity<ApiResponse<CardHoldResult>> cardDebit(
            @PathVariable UUID id,
            @Valid @RequestBody CardDebitRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok(ApiResponse.ok(accountService.cardDebit(id, request, serviceActor(jwt))));
    }

    /** A service account has no preferred_username of a person; fall back to the client id. */
    private static String serviceActor(Jwt jwt) {
        if (jwt == null) return "system";
        String user = jwt.getClaimAsString("preferred_username");
        return user != null ? user : jwt.getClaimAsString("azp");
    }

    @DeleteMapping("/{id}/holds/{holdId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Release a specific hold on an account")
    public ResponseEntity<ApiResponse<AccountHoldResponse>> releaseHold(
            @PathVariable UUID id,
            @PathVariable UUID holdId,
            @AuthenticationPrincipal Jwt jwt) {
        String actor = jwt != null ? jwt.getClaimAsString("preferred_username") : "system";
        return ResponseEntity.ok(ApiResponse.ok(accountService.releaseHold(id, holdId, actor)));
    }
}
