package com.cba.charge;

import com.cba.common.response.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Loan-fee caps the bank keeps up to date as the regulator revises them (L.4). */
@RestController
@RequestMapping("/api/v1/charge-caps")
@RequiredArgsConstructor
@SecurityRequirement(name = "oauth2")
@Tag(name = "Charges", description = "Charge definitions, loan charges and the regulator's caps on loan fees")
public class ChargeCapController {

    private final ChargeCapService chargeCapService;

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "List loan-fee cap rules",
            description = "Every rule, newest first within a category, or only those in force on `date`.")
    public ResponseEntity<ApiResponse<List<ChargeCapResponse>>> listChargeCaps(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return ResponseEntity.ok(ApiResponse.ok(chargeCapService.list(date)));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Get a loan-fee cap rule")
    public ResponseEntity<ApiResponse<ChargeCapResponse>> getChargeCap(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.ok(chargeCapService.get(id)));
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Add a loan-fee cap rule",
            description = "Starts today at the earliest and may not overlap another rule of the same category and "
                    + "currency scope (400 OVERLAPPING_CAPS).")
    public ResponseEntity<ApiResponse<ChargeCapResponse>> createChargeCap(@Valid @RequestBody ChargeCapRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(chargeCapService.create(request)));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Change or end a loan-fee cap rule",
            description = "A rule not yet in force can change in full; one in force can only get an end date, today "
                    + "at the earliest (409 CHARGE_CAP_IN_FORCE).")
    public ResponseEntity<ApiResponse<ChargeCapResponse>> updateChargeCap(
            @PathVariable UUID id, @Valid @RequestBody ChargeCapRequest request) {
        return ResponseEntity.ok(ApiResponse.ok(chargeCapService.update(id, request)));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Delete a loan-fee cap rule not yet in force",
            description = "A rule in force or past is ended instead (409 CHARGE_CAP_IN_FORCE).")
    public ResponseEntity<ApiResponse<Void>> deleteChargeCap(@PathVariable UUID id) {
        chargeCapService.delete(id);
        return ResponseEntity.ok(ApiResponse.ok(null));
    }
}
