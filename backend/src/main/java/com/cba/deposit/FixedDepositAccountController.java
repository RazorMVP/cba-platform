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

@Tag(name = "Fixed Deposit Accounts", description = "Fixed-term deposit account lifecycle — open, approve, activate, premature close and maturity")
@RestController
@RequestMapping("/api/v1/fixeddepositaccounts")
@RequiredArgsConstructor
public class FixedDepositAccountController {

    private final FixedDepositService service;

    @Operation(summary = "List fixed deposit accounts (optionally filtered by ?customerId=)")
    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN','TELLER') or (hasRole('CUSTOMER') and @customerAccess.isCustomer(#customerId))")
    public ApiResponse<Page<FixedDepositAccountResponse>> list(
            @RequestParam(required = false) UUID customerId,
            Pageable pageable) {
        return ApiResponse.ok(service.listAccounts(customerId, pageable));
    }

    @Operation(summary = "Get a fixed deposit account by ID")
    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER') or (hasRole('CUSTOMER') and @customerAccess.isFixedDepositOwner(#id))")
    public ApiResponse<FixedDepositAccountResponse> get(@PathVariable UUID id) {
        return ApiResponse.ok(service.getAccountResponse(id));
    }

    @Operation(summary = "No longer opens new applications — 410 OPEN_AS_FIXED_DEPOSIT_ACCOUNT",
            description = "A.2 (decision D3a): term deposits run on the deposit-account engine, not this module. "
                    + "New fixed deposits are opened as deposit accounts: POST /api/v1/accounts with a FIXED_DEPOSIT deposit product. Their term and maturity are added in GL posting PR 3. "
                    + "Applications already submitted can still be read and decided (approve | reject).")
    @PostMapping
    @PreAuthorize("hasAnyRole('ADMIN','TELLER')")
    public ApiResponse<Void> submit() {
        throw new CbaException("OPEN_AS_FIXED_DEPOSIT_ACCOUNT",
                "New fixed deposits are opened as deposit accounts: POST /api/v1/accounts with a FIXED_DEPOSIT deposit product. Their term and maturity are added in GL posting PR 3.",
                HttpStatus.GONE);
    }

    @Operation(summary = "Decide an application (?command=approve|reject)",
            description = "approve and reject need a SUBMITTED application (else 409 INVALID_ACCOUNT_STATE). "
                    + "activate, prematureClose and mature move money and answer 501 NOT_BUILT_YET until the cash "
                    + "and its journal are built (GL posting PR 3). Any other command is 400 UNKNOWN_COMMAND.")
    @PostMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER')")
    public ApiResponse<FixedDepositAccountResponse> command(
            @PathVariable UUID id,
            @RequestParam String command) {
        return ApiResponse.ok(service.command(id, command));
    }
}
