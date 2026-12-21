package com.cba.card.card;

import com.cba.card.auth.AuthorizationLog;
import com.cba.card.auth.CardAuthorizationService;
import com.cba.card.common.ApiResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/cards")
@RequiredArgsConstructor
public class CardController {

    private final CardService cardService;
    private final CardAuthorizationService cardAuthorizationService;

    /** Issue a new card. */
    @PostMapping
    @PreAuthorize("hasAnyRole('ADMIN','TELLER')")
    public ResponseEntity<ApiResponse<Card>> issueCard(@Valid @RequestBody IssueCardRequest req) {
        Card card = cardService.issueCard(
                req.productId(), req.customerId(), req.linkedEntityId(),
                req.virtual() != null && req.virtual(),
                req.pan(), req.expiryDate(),
                req.currencyCode());
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(card));
    }

    /*
     * The read endpoints below also admit CARD_READER: the realm role held only by the
     * backend's service account (Keycloak client cba-backend-service), which reads cards
     * for Open Banking. It reaches nothing that changes a card.
     */

    /** List cards for a customer. */
    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN','TELLER','CARD_READER')")
    public ResponseEntity<ApiResponse<List<Card>>> listCards(
            @RequestParam(required = false) UUID customerId) {
        List<Card> cards = customerId != null
                ? cardService.findByCustomer(customerId)
                : List.of();
        return ResponseEntity.ok(ApiResponse.ok(cards));
    }

    /** Get a single card. */
    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER','CARD_READER')")
    public ResponseEntity<ApiResponse<Card>> getCard(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.ok(cardService.findById(id)));
    }

    /**
     * Available balance for a card — called by the backend monolith's Open Banking layer.
     * Routes internally to wallet / account / credit-line based on card type.
     */
    @GetMapping("/{id}/balance")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER','CARD_READER')")
    public ResponseEntity<ApiResponse<CardAuthorizationService.BalanceResult>> getBalance(
            @PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.ok(cardAuthorizationService.getAvailableBalance(id)));
    }

    /**
     * Authorization history (approved and declined, newest first) — the backend's Open
     * Banking card transactions. The backend had always called this path; until it existed
     * the call failed and card transactions were empty.
     */
    @GetMapping("/{id}/authorizations")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER','CARD_READER')")
    public ResponseEntity<ApiResponse<List<AuthorizationLog>>> getCardAuthorizations(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.ok(cardAuthorizationService.getHistory(id)));
    }

    /** Lifecycle commands: block, unblock, cancel, activate, replace. */
    @PostMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN','TELLER')")
    public ResponseEntity<ApiResponse<Card>> command(
            @PathVariable UUID id,
            @RequestParam String command) {
        Card card = cardService.executeCommand(id, command);
        return ResponseEntity.ok(ApiResponse.ok(card));
    }

    // NOTE: GET /api/v1/cards/products is served by CardProductController.list().
    // A stub listProducts() here previously mapped the same route and caused an
    // "Ambiguous mapping" startup failure — removed.

    // ── Inner DTOs ────────────────────────────────────────────────────────────

    // Own schema name: springdoc names schemas by simple class name, and CardApiController also has an
    // IssueCardRequest — without this the OpenAPI contract showed only that one for both endpoints.
    @Schema(name = "StaffIssueCardRequest")
    public record IssueCardRequest(
            @NotNull UUID productId,
            @NotNull UUID customerId,
            UUID linkedEntityId,
            Boolean virtual,
            @NotNull String pan,
            @NotNull String expiryDate,
            // No cvv: card-service doesn't store it (backlog 2 PR B, D1a); a cvv sent by an older client is ignored.
            /** The card's currency, ISO 4217 numeric or alphabetic (566 or NGN; stored alphabetic). Required. */
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "NGN") String currencyCode) {}
}
