package com.cba.share;

import com.cba.common.response.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@Tag(name = "Share Accounts", description = "Equity share accounts for cooperative/MFI institutions — apply, approve, activate, purchase shares, redeem and close")
@RestController
@RequestMapping("/api/v1/shareaccounts")
@RequiredArgsConstructor
public class ShareAccountController {

    private final ShareService service;

    @Operation(summary = "List share accounts, optionally filtered by ?customerId=")
    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN','TELLER') or (hasRole('CUSTOMER') and @customerAccess.isCustomer(#customerId))")
    public ApiResponse<Page<ShareAccountResponse>> list(
            @RequestParam(required = false) UUID customerId,
            Pageable pageable) {
        return ApiResponse.ok(service.listAccounts(customerId, pageable));
    }

    @Operation(summary = "Get a share account by ID")
    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER') or (hasRole('CUSTOMER') and @customerAccess.isShareAccountOwner(#id))")
    public ApiResponse<ShareAccountResponse> get(@PathVariable UUID id) {
        return ApiResponse.ok(service.getAccountResponse(id));
    }

    @Operation(summary = "Submit a new share account application")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('ADMIN','TELLER') or (hasRole('CUSTOMER') and @customerAccess.isCustomer(#req.customerId()))")
    public ApiResponse<ShareAccountResponse> apply(@Valid @RequestBody ShareService.ApplySharesRequest req) {
        return ApiResponse.ok(service.applyForShares(req));
    }

    @Operation(summary = "Decide an application (?command=approve|reject)",
            description = "approve and reject need a SUBMITTED application (else 409 INVALID_ACCOUNT_STATE). "
                    + "activate (issues the shares) and close (pays their value out) move money and answer "
                    + "501 NOT_BUILT_YET until the cash and its journal are built (GL posting PR 3). "
                    + "Any other command is 400 UNKNOWN_COMMAND.")
    @PostMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER')")
    public ApiResponse<ShareAccountResponse> command(
            @PathVariable UUID id,
            @RequestParam String command) {
        return ApiResponse.ok(service.command(id, command));
    }

    @Operation(summary = "List share transactions for an account")
    @GetMapping("/{id}/transactions")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER') or (hasRole('CUSTOMER') and @customerAccess.isShareAccountOwner(#id))")
    public ApiResponse<Page<ShareTransactionResponse>> transactions(
            @PathVariable UUID id, Pageable pageable) {
        return ApiResponse.ok(service.getTransactions(id, pageable));
    }

    @Operation(summary = "Post a share transaction (?type=purchase|redeem)",
            description = "Purchase and redeem move money for the shares' price and answer 501 NOT_BUILT_YET "
                    + "until the cash and its journal are built (GL posting PR 3).")
    @PostMapping("/{id}/transactions")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('ADMIN','TELLER')")
    public ApiResponse<ShareTransactionResponse> purchase(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "purchase") String type,
            @RequestBody ShareService.ShareTransactionRequest req) {
        return ApiResponse.ok(service.transaction(id, type));
    }
}
