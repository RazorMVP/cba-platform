package com.cba.card.auth;

import com.cba.card.card.CardService;
import com.cba.card.token.TokenService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;

/**
 * Internal endpoints called exclusively by fep-service.
 *
 * <p>{@code /api/v1/internal/**} requires a JWT with realm role FEP_SERVICE (Keycloak client
 * cba-fep-service) — see {@link com.cba.card.config.SecurityConfig#internalChain}.
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/internal")
@RequiredArgsConstructor
public class CardAuthorizationController {

    private final CardAuthorizationService authorizationService;
    private final CardService              cardService;
    private final TokenService             tokenService;

    /** Primary authorization endpoint — called by FEP for every 0100/0200 message. */
    @PostMapping("/authorize")
    public ResponseEntity<CardAuthResponse> authorize(@RequestBody CardAuthRequest req) {
        log.debug("Authorization request: STAN={} PAN={}****",
                req.stan(), req.pan() != null && req.pan().length() >= 6 ? req.pan().substring(0, 6) : "??");
        CardAuthResponse response = authorizationService.authorize(req);
        return ResponseEntity.ok(response);
    }

    /** Advice recording — called by FEP for 0120/0220 single-message advice. */
    @PostMapping("/advise")
    public ResponseEntity<CardAuthResponse> recordAdvice(@RequestBody AdviceRequest req) {
        CardAuthResponse response = authorizationService.recordAdvice(req.pan(), req.amount(), req.stan());
        return ResponseEntity.ok(response);
    }

    /** Reversal — called by FEP for 0400/0420 (Reversal Request/Advice). Idempotent. */
    @PostMapping("/reverse")
    public ResponseEntity<ReverseResponse> reverse(@RequestBody ReverseRequest req) {
        String rc = authorizationService.reverse(req.pan(), req.amount(), req.stan(), req.originalDataElements(),
                req.billingAmount(), req.billingCurrencyCode(), req.terminalId());
        return ResponseEntity.ok(new ReverseResponse(rc));
    }

    /**
     * De-tokenization — called by FEP when PAN starts with token BIN prefix (9999xx).
     * POST with a body (not GET/query) so the DPAN never lands in access/proxy logs.
     */
    @PostMapping("/detokenize")
    public ResponseEntity<DetokenizeResponse> detokenize(@RequestBody DetokenizeRequest req) {
        String dpan = req.dpan();
        try {
            String realPan = tokenService.detokenize(dpan);
            return ResponseEntity.ok(new DetokenizeResponse(realPan));
        } catch (Exception e) {
            // Fall back to DPAN itself — FEP will decline with correct RC from card lookup miss
            log.warn("Detokenize failed for DPAN prefix {}****: {}",
                    dpan != null ? dpan.substring(0, Math.min(6, dpan.length())) : "??", e.getMessage());
            return ResponseEntity.ok(new DetokenizeResponse(dpan));
        }
    }

    // ── DTOs ──────────────────────────────────────────────────────────────────

    public record AdviceRequest(String pan, BigDecimal amount, String stan) {}

    /** FEP detokenize request — DPAN in the body (not a query param) to keep it out of logs. */
    public record DetokenizeRequest(String dpan) {}

    public record DetokenizeResponse(String pan) {}

    /**
     * FEP reversal request (DE2 PAN, DE4 amount, DE11 STAN, DE90 original data elements; DE6/DE51 the
     * cardholder billing amount and currency when the scheme sends them).
     */
    /** {@code terminalId}: the 0400's DE41 (2.1 PR B); null from a sender that doesn't send it. */
    public record ReverseRequest(String pan, BigDecimal amount, String stan, String originalDataElements,
                                 BigDecimal billingAmount, String billingCurrencyCode, String terminalId) {}

    /** FEP reads {@code responseCode} to build the 0410/0430 reply. */
    public record ReverseResponse(String responseCode) {}
}
