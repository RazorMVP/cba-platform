package com.cba.product;

import com.cba.common.response.ApiResponse;
import com.cba.product.dto.RateChartRequest;
import com.cba.product.dto.RateChartResponse;
import com.cba.product.dto.RateQuoteResponse;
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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Rate charts of term deposit products, and the rate a deposit would book (deposit open items R). */
@RestController
@RequiredArgsConstructor
@SecurityRequirement(name = "oauth2")
@Tag(name = "Products", description = "Loan and Deposit product catalogue management")
public class RateChartController {

    private final RateChartService rateChartService;

    @GetMapping("/api/v1/deposit-products/{id}/rate-charts")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER', 'CUSTOMER')")
    @Operation(summary = "List a term deposit product's rate charts, the latest first")
    public ResponseEntity<ApiResponse<List<RateChartResponse>>> listRateCharts(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.ok(rateChartService.list(id)));
    }

    @PostMapping("/api/v1/deposit-products/{id}/rate-charts")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Add a rate chart: rates by term and amount band, in force from a date")
    public ResponseEntity<ApiResponse<RateChartResponse>> createRateChart(
            @PathVariable UUID id, @Valid @RequestBody RateChartRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(rateChartService.create(id, request)));
    }

    @PutMapping("/api/v1/deposit-products/{id}/rate-charts/{chartId}")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Update a rate chart (slabs replaced); a chart deposits booked from can only be renamed or ended")
    public ResponseEntity<ApiResponse<RateChartResponse>> updateRateChart(
            @PathVariable UUID id, @PathVariable UUID chartId, @Valid @RequestBody RateChartRequest request) {
        return ResponseEntity.ok(ApiResponse.ok(rateChartService.update(id, chartId, request)));
    }

    @DeleteMapping("/api/v1/deposit-products/{id}/rate-charts/{chartId}")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Delete a rate chart no deposit booked its rate from")
    public ResponseEntity<ApiResponse<Void>> deleteRateChart(@PathVariable UUID id, @PathVariable UUID chartId) {
        rateChartService.delete(id, chartId);
        return ResponseEntity.ok(ApiResponse.ok(null));
    }

    @GetMapping("/api/v1/deposit-products/{id}/rate")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER', 'CUSTOMER')")
    @Operation(summary = "The rate a deposit of this amount and term would book on a date (today by default); "
            + "for a recurring deposit, amount is the instalment")
    public ResponseEntity<ApiResponse<RateQuoteResponse>> quoteRate(
            @PathVariable UUID id,
            @RequestParam BigDecimal amount,
            @RequestParam int period,
            @RequestParam LockInFrequencyType periodType,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return ResponseEntity.ok(ApiResponse.ok(rateChartService.quote(id, amount, period, periodType, date)));
    }
}
