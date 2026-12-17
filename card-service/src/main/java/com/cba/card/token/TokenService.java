package com.cba.card.token;

import com.cba.card.card.Luhn;
import com.cba.card.card.CardSecrets;
import com.cba.card.card.CardService;
import com.cba.card.common.CbaException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Simulated EMVCo Token Service Provider (TSP) — internal token vault.
 *
 * <p>Generates a DPAN (Device PAN) in the token BIN range (9999xx prefix).
 * The DPAN has the same length as the real PAN. When FEP detects a 9999
 * prefix in DE2, it calls {@code /api/v1/internal/detokenize} to resolve
 * the real PAN before authorization.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TokenService {

    @Value("${card.token.bin-prefix:9999}")
    private String tokenBinPrefix;

    private final TokenVaultRepository tokenVaultRepository;
    private final CardService          cardService;
    private final CardSecrets          cardSecrets;

    @Transactional
    public TokenResponse tokenize(UUID cardId, UUID customerId) {
        var card = cardService.findById(cardId);

        String dpan     = generateDpan(card.getPanSuffix());
        String tokenRef = UUID.randomUUID().toString();
        String dpanHash = cardService.hashPan(dpan);
        String panHash  = card.getPanHash();

        TokenVault token = new TokenVault();
        token.setDpanEncrypted(cardSecrets.encrypt(dpan));
        token.setDpanHash(dpanHash);
        token.setPanHash(panHash);
        token.setTokenRef(tokenRef);
        token.setStatus("ACTIVE");
        token.setCustomerId(customerId);
        token.setCardId(cardId);
        token.setExpiresAt(OffsetDateTime.now().plusYears(3));
        tokenVaultRepository.save(token);

        log.info("Token issued: card={} tokenRef={} dpan={}****", cardId, tokenRef,
                dpan.substring(0, 6));
        return new TokenResponse(dpan, card.getExpiryDate(), tokenRef);
    }

    /** Resolve DPAN → real PAN. Called by FEP de-tokenization endpoint. */
    @Transactional(readOnly = true)
    public String detokenize(String dpan) {
        String dpanHash = cardService.hashPan(dpan);
        TokenVault token = tokenVaultRepository.findByDpanHash(dpanHash)
                .orElseThrow(() -> CbaException.notFound("TOKEN_NOT_FOUND",
                        "No active token found for DPAN"));
        if (!"ACTIVE".equals(token.getStatus())) {
            throw CbaException.badRequest("TOKEN_INACTIVE",
                    "Token is " + token.getStatus() + " and cannot be used");
        }
        // Resolve real PAN via card pan_hash → card → decrypt pan_encrypted (the one runtime decrypt; PR C adds
        // the acquirer settlement file)
        var card = cardService.findByPanHash(token.getPanHash());
        return cardSecrets.decrypt(card.getPanEncrypted());
    }

    @Transactional
    public void suspend(String tokenRef) {
        updateStatus(tokenRef, "SUSPENDED");
    }

    @Transactional
    public void delete(String tokenRef) {
        updateStatus(tokenRef, "DELETED");
    }

    private void updateStatus(String tokenRef, String status) {
        TokenVault token = tokenVaultRepository.findByTokenRef(tokenRef)
                .orElseThrow(() -> CbaException.notFound("TOKEN_NOT_FOUND", "Token not found: " + tokenRef));
        token.setStatus(status);
        tokenVaultRepository.save(token);
    }

    /** Account digits of DPANs; a field so a test can make them repeat (never a seeded RNG in production). */
    java.util.random.RandomGenerator numberRandom = new java.security.SecureRandom();

    /**
     * DPAN, 16 digits: token BIN prefix + random account digits (SecureRandom) + a digit that makes the whole
     * number pass the Luhn check + the card's last four (kept for display) (2.1: it failed the Luhn check
     * terminals make, and a repeat on UNIQUE dpan_hash was a 500 — now a DPAN already in the vault is drawn
     * again). Random, not a sequence: sequential tokens could be enumerated (commit security review).
     */
    private String generateDpan(String originalSuffix) {
        String last4 = originalSuffix != null && originalSuffix.length() == 4 ? originalSuffix : "0000";
        for (int attempt = 0; attempt < 100; attempt++) {
            String withoutLast4 = Luhn.randomCardNumber(tokenBinPrefix, 16 - last4.length(), numberRandom);
            // The check position moves in front of the last four; completeAt recomputes it for the whole number.
            String dpan = Luhn.completeAt(withoutLast4 + last4, withoutLast4.length() - 1);
            if (tokenVaultRepository.findByDpanHash(cardService.hashPan(dpan)).isEmpty()) return dpan;
        }
        throw CbaException.conflict("TOKEN_NUMBER_RANGE_EXHAUSTED", "No free token number found");
    }

    public record TokenResponse(String dpan, String expiryDate, String tokenRef) {}
}
