package com.cba.deposit;

import com.cba.common.exception.CbaException;
import com.cba.common.response.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@Tag(name = "Recurring Deposit Accounts", description = "Recurring savings plan account lifecycle — open, approve, activate, premature close and maturity")
@RestController
@RequestMapping("/api/v1/recurringdepositaccounts")
@RequiredArgsConstructor
public class RecurringDepositAccountController {

    private final RecurringDepositService service;

    @Operation(summary = "List recurring deposit accounts (optionally filtered by ?customerId=)")
    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN','TELLER') or (hasRole('CUSTOMER') and @customerAccess.isCustomer(#customerId))")
    public ApiResponse<Page<RecurringDepositAccountResponse>> list(
            @RequestParam(required = false) UUID customerId,
            Pageable pageable) {
        return ApiResponse.ok(service.listAccounts(customerId, pageable));
    }

    @Operation(summary = "Get a recurring deposit account by ID")
    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER') or (hasRole('CUSTOMER') and @customerAccess.isRecurringDepositOwner(#id))")
    public ApiResponse<RecurringDepositAccountResponse> get(@PathVariable UUID id) {
        return ApiResponse.ok(service.getAccountResponse(id));
    }

    @Operation(summary = "No longer opens new applications — 410 RECURRING_DEPOSIT_NOT_AVAILABLE",
            description = "A.2 (decision D3a): term deposits run on the deposit-account engine, not this module. "
                    + "New recurring deposits are opened as deposit accounts: POST /api/v1/accounts with a RECURRING_DEPOSIT deposit product (GL posting PR 3e). "
                    + "Applications already submitted can still be read and decided (approve | reject).")
    @PostMapping
    @PreAuthorize("hasAnyRole('ADMIN','TELLER')")
    public ApiResponse<Void> submit() {
        throw new CbaException("RECURRING_DEPOSIT_NOT_AVAILABLE",
                "New recurring deposits are opened as deposit accounts: POST /api/v1/accounts with a RECURRING_DEPOSIT deposit product.",
                HttpStatus.GONE);
    }

    @Operation(summary = "Decide an application (?command=approve|reject)",
            description = "approve and reject need a SUBMITTED application (else 409 INVALID_ACCOUNT_STATE). "
                    + "activate, prematureClose and mature move money and answer 501 NOT_BUILT_YET until the cash "
                    + "and its journal are built (GL posting PR 3). Any other command is 400 UNKNOWN_COMMAND.")
    @PostMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER')")
    public ApiResponse<RecurringDepositAccountResponse> command(
            @PathVariable UUID id,
            @RequestParam String command) {
        return ApiResponse.ok(service.command(id, command));
    }
}
