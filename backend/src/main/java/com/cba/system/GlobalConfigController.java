package com.cba.system;

import com.cba.accounting.FunctionalCurrency;
import com.cba.common.response.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@Tag(name = "Global Configuration", description = "Platform-wide key-value settings — toggle feature flags, set thresholds and adjust system behaviour")
@RestController
@RequestMapping("/api/v1/configurations")
@RequiredArgsConstructor
public class GlobalConfigController {

    private final SystemConfigService service;
    private final FunctionalCurrency functionalCurrency;

    /** The bank's own currency — the default for new products, sessions and placements (C.1). */
    public record BankCurrencyResponse(String currencyCode) {}

    @Operation(summary = "The bank's functional currency (IAS 21) — the default currency of new records",
            description = "Readable by tellers, unlike the full configuration list. "
                    + "400 FUNCTIONAL_CURRENCY_NOT_CONFIGURED when it isn't set.")
    @GetMapping("/functional-currency")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    public ApiResponse<BankCurrencyResponse> bankCurrency() {
        return ApiResponse.ok(new BankCurrencyResponse(functionalCurrency.get()));
    }

    @Operation(summary = "List all global configuration entries")
    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<List<GlobalConfiguration>> list() {
        return ApiResponse.ok(service.listConfigs());
    }

    @Operation(summary = "Get a global configuration entry by ID")
    @GetMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<GlobalConfiguration> get(@PathVariable UUID id) {
        return ApiResponse.ok(service.getConfig(id));
    }

    @Operation(summary = "Update a global configuration entry")
    @PutMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<GlobalConfiguration> update(
            @PathVariable UUID id,
            @RequestBody SystemConfigService.UpdateGlobalConfigRequest req) {
        return ApiResponse.ok(service.updateConfig(id, req));
    }
}
