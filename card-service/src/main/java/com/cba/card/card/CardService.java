package com.cba.card.card;

import com.cba.card.common.BankTime;
import com.cba.card.bin.BinService;
import com.cba.card.common.CbaException;
import com.cba.card.common.CurrencyCodes;
import com.cba.card.limits.CardLimit;
import com.cba.card.limits.CardLimitRepository;
import com.cba.card.openbanking.webhook.WebhookService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class CardService {

    private final CardRepository            cardRepository;
    private final CardProductRepository     cardProductRepository;
    private final PhysicalCardOrderRepository physicalCardOrderRepository;
    private final CardLimitRepository       cardLimitRepository;
    private final BinService                binService;
    private final CardSecrets               cardSecrets;

    @Value("${card.pan.hmac-key}")
    private String panHmacKey;

    /** Injected lazily to avoid circular dependency with WebhookDeliveryService. */
    @Lazy @Autowired
    private WebhookService webhookService;


    // ── Issue Card ────────────────────────────────────────────────────────────

    /**
     * BaaS-facing convenience overload — auto-generates PAN and expiry (no CVV: the HSM derives it).
     * Use this from the Card API when the caller provides only product/customer/entity IDs.
     * In production this data comes from the card bureau; here we generate test values.
     */
    @Transactional
    public Card issueCard(UUID productId, UUID customerId, UUID linkedEntityId, boolean virtual,
                          String currencyCode) {
        CurrencyCodes.requireAlphabetic(currencyCode); // refused before a card number is drawn
        CardProduct product = cardProductRepository.findById(productId)
                .orElseThrow(() -> CbaException.notFound("CARD_PRODUCT_NOT_FOUND",
                        "Card product not found: " + productId));
        String pan    = nextCardNumber(product.getBinRangeStart());
        String expiry = BankTime.month().plusYears(4).format(DateTimeFormatter.ofPattern("yyMM"));
        Card saved    = issueCard(productId, customerId, linkedEntityId, virtual, pan, expiry, currencyCode);
        try {
            webhookService.publishEvent("CARD.ISSUED", Map.of("cardId", saved.getId(),
                    "customerId", customerId, "virtual", virtual));
        } catch (Exception e) {
            log.warn("Webhook publish failed for CARD.ISSUED: {}", e.getMessage());
        }
        return saved;
    }

    @Transactional
    public Card issueCard(UUID productId, UUID customerId, UUID linkedEntityId,
                          boolean virtual, String pan, String expiry,
                          String currencyCode) {
        // The card's issue currency (card_limits.currency_code): never assumed — card-service doesn't know the
        // bank's currency (C.4; the BaaS path stored the simulator's "840" until then).
        String issueCurrency = CurrencyCodes.requireAlphabetic(currencyCode);
        CardProduct product = cardProductRepository.findById(productId)
                .orElseThrow(() -> CbaException.notFound("CARD_PRODUCT_NOT_FOUND",
                        "Card product not found: " + productId));

        String panHash   = hashPan(pan);
        if (cardRepository.existsByPanHash(panHash)) {
            throw CbaException.conflict("CARD_ALREADY_EXISTS", "A card with this PAN is already registered");
        }

        Card card = new Card();
        card.setPanEncrypted(cardSecrets.encrypt(pan));
        card.setPanHash(panHash);
        card.setPanPrefix(pan.substring(0, Math.min(8, pan.length())));
        card.setPanSuffix(pan.substring(Math.max(0, pan.length() - 4)));
        card.setExpiryDate(expiry);
        card.setCardType(product.getCardType());
        card.setStatus(virtual ? CardStatus.ACTIVE : CardStatus.ISSUED);
        card.setVirtualFlag(virtual);
        card.setCustomerId(customerId);
        card.setLinkedEntityId(linkedEntityId);
        card.setProduct(product);

        Card saved = cardRepository.save(card);

        // Create default limits
        CardLimit limit = new CardLimit();
        limit.setCard(saved);
        limit.setDailyPurchaseLimit(product.getDefaultDailyLimit());
        limit.setDailyWithdrawalLimit(product.getDefaultDailyLimit().multiply(BigDecimal.valueOf(0.4)));
        limit.setPerTxnLimit(product.getDefaultDailyLimit().multiply(BigDecimal.valueOf(0.2)));
        limit.setMonthlyLimit(product.getDefaultDailyLimit().multiply(BigDecimal.valueOf(4)));
        limit.setCurrencyCode(issueCurrency);
        cardLimitRepository.save(limit);

        // For physical cards, create an order record
        if (!virtual) {
            PhysicalCardOrder order = new PhysicalCardOrder();
            order.setCard(saved);
            order.setStatus("ORDERED");
            physicalCardOrderRepository.save(order);
        }

        log.info("Card issued: id={} type={} customer={} virtual={}",
                saved.getId(), product.getCardType(), customerId, virtual);
        return saved;
    }

    // ── Lifecycle Commands ────────────────────────────────────────────────────

    @Transactional
    public Card executeCommand(UUID cardId, String command) {
        Card card = findById(cardId);
        switch (command.toLowerCase()) {
            case "block"   -> block(card);
            case "unblock" -> unblock(card);
            case "cancel"  -> cancel(card);
            case "activate"-> activate(card);
            case "replace" -> replace(card);
            default        -> throw CbaException.badRequest("INVALID_COMMAND", "Unknown command: " + command);
        }
        Card saved = cardRepository.save(card);
        // Fire card lifecycle webhook
        try {
            String eventType = switch (command.toLowerCase()) {
                case "block"    -> "CARD.BLOCKED";
                case "unblock"  -> "CARD.UNBLOCKED";
                case "activate" -> "CARD.ACTIVATED";
                default         -> null;
            };
            if (eventType != null) {
                webhookService.publishEvent(eventType, Map.of("cardId", cardId, "status", saved.getStatus()));
            }
        } catch (Exception e) {
            log.warn("Webhook publish failed for card command {}: {}", command, e.getMessage());
        }
        return saved;
    }

    // ── Cardholder Controls ───────────────────────────────────────────────────

    /**
     * Freeze and the contactless / card-not-present / international switches. Freeze goes through the
     * block/unblock commands (same state rules and events); a null switch is left as it is. Turning
     * international off needs the card's home country, so it's refused when the card's BIN range has none —
     * the switch could never decline anything. {@code CARD.CONTROLS_CHANGED} fires when a switch changes.
     */
    @Transactional
    public Card updateControls(UUID cardId, Boolean freeze, Boolean contactlessEnabled,
                               Boolean cnpEnabled, Boolean internationalEnabled) {
        Card card = findById(cardId);
        if (Boolean.TRUE.equals(freeze)) {
            card = executeCommand(cardId, "block");
        } else if (Boolean.FALSE.equals(freeze)) {
            card = executeCommand(cardId, "unblock");
        }
        if (Boolean.FALSE.equals(internationalEnabled) && card.isInternationalEnabled()
                && issuingCountry(card) == null) {
            throw CbaException.badRequest("CARD_COUNTRY_UNKNOWN",
                    "International use can't be turned off: the card's BIN range has no country");
        }
        boolean changed = false;
        if (contactlessEnabled != null && contactlessEnabled != card.isContactlessEnabled()) {
            card.setContactlessEnabled(contactlessEnabled);
            changed = true;
        }
        if (cnpEnabled != null && cnpEnabled != card.isCnpEnabled()) {
            card.setCnpEnabled(cnpEnabled);
            changed = true;
        }
        if (internationalEnabled != null && internationalEnabled != card.isInternationalEnabled()) {
            card.setInternationalEnabled(internationalEnabled);
            changed = true;
        }
        if (!changed) return card;
        Card saved = cardRepository.save(card);
        try {
            webhookService.publishEvent("CARD.CONTROLS_CHANGED", Map.of(
                    "cardId", cardId,
                    "contactlessEnabled", saved.isContactlessEnabled(),
                    "cnpEnabled", saved.isCnpEnabled(),
                    "internationalEnabled", saved.isInternationalEnabled()));
        } catch (Exception e) {
            log.warn("Webhook publish failed for card controls {}: {}", cardId, e.getMessage());
        }
        return saved;
    }

    /** The card's home country (ISO 3166 alpha-3) from its BIN range, or {@code null} when unknown. */
    public String issuingCountry(Card card) {
        return binService.issuingCountry(card.getPanPrefix());
    }

    /**
     * The currency the card was issued in ({@code card_limits.currency_code}, required at issue), as recorded —
     * numeric or alphabetic ISO 4217 — or null when the card has no limits row.
     */
    @Transactional(readOnly = true)
    public String issueCurrency(Card card) {
        return cardLimitRepository.findByCardId(card.getId()).map(CardLimit::getCurrencyCode).orElse(null);
    }

    private void block(Card card) {
        if (card.getStatus() != CardStatus.ACTIVE) {
            throw CbaException.badRequest("INVALID_STATE", "Only ACTIVE cards can be blocked");
        }
        card.setStatus(CardStatus.BLOCKED);
    }

    private void unblock(Card card) {
        if (card.getStatus() != CardStatus.BLOCKED) {
            throw CbaException.badRequest("INVALID_STATE", "Only BLOCKED cards can be unblocked");
        }
        card.setStatus(CardStatus.ACTIVE);
    }

    private void cancel(Card card) {
        if (card.getStatus() == CardStatus.CANCELLED) {
            throw CbaException.badRequest("INVALID_STATE", "Card is already cancelled");
        }
        card.setStatus(CardStatus.CANCELLED);
    }

    private void activate(Card card) {
        if (card.getStatus() != CardStatus.ACTIVATION_PENDING && card.getStatus() != CardStatus.ISSUED) {
            throw CbaException.badRequest("INVALID_STATE", "Card cannot be activated from state: " + card.getStatus());
        }
        card.setStatus(CardStatus.ACTIVE);
    }

    private void replace(Card card) {
        // Mark current card as cancelled — caller must issue a new card
        card.setStatus(CardStatus.CANCELLED);
        log.info("Card {} marked CANCELLED for replacement", card.getId());
    }

    // ── PIN Management ────────────────────────────────────────────────────────

    @Transactional
    public void incrementPinRetry(UUID cardId) {
        Card card = findById(cardId);
        card.setPinRetryCount((short) (card.getPinRetryCount() + 1));
        if (card.getPinRetryCount() >= 3) {
            card.setStatus(CardStatus.BLOCKED);
            log.warn("Card {} blocked: PIN retry limit exceeded", cardId);
        }
        cardRepository.save(card);
    }

    @Transactional
    public void resetPinRetry(UUID cardId) {
        Card card = findById(cardId);
        card.setPinRetryCount((short) 0);
        card.setPinSet(true);
        cardRepository.save(card);
    }

    // ── CoB — mark expired cards ──────────────────────────────────────────────

    @Transactional
    public int expireCards() {
        String currentYYMM = BankTime.month().format(DateTimeFormatter.ofPattern("yyMM"));
        List<Card> active = cardRepository.findByStatus(CardStatus.ACTIVE);
        int expired = 0;
        for (Card card : active) {
            if (card.getExpiryDate().compareTo(currentYYMM) < 0) {
                card.setStatus(CardStatus.EXPIRED);
                cardRepository.save(card);
                try {
                    webhookService.publishEvent("CARD.EXPIRED",
                            Map.of("cardId", card.getId(), "expiryDate", card.getExpiryDate()));
                } catch (Exception e) {
                    log.warn("Webhook publish failed for CARD.EXPIRED: {}", e.getMessage());
                }
                expired++;
            }
        }
        log.info("CoB: expired {} cards", expired);
        return expired;
    }

    // ── Queries ───────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Card findById(UUID id) {
        return cardRepository.findById(id)
                .orElseThrow(() -> CbaException.notFound("CARD_NOT_FOUND", "Card not found: " + id));
    }

    /**
     * A PAN with no card is an expected answer (the caller declines with RC 14), so it must
     * not mark the caller's transaction rollback-only: that turned every unknown-card
     * authorization into a 500 and rolled back its authorization-log row.
     */
    @Transactional(readOnly = true, noRollbackFor = CbaException.class)
    public Card findByPanHash(String pan) {
        return cardRepository.findByPanHash(hashPan(pan))
                .orElseThrow(() -> CbaException.notFound("CARD_NOT_FOUND", "Card not found for PAN"));
    }

    @Transactional(readOnly = true)
    public List<Card> findAll() {
        return cardRepository.findAll();
    }

    @Transactional(readOnly = true)
    public List<Card> findByCustomer(UUID customerId) {
        return cardRepository.findByCustomerIdOrderByCreatedAtDesc(customerId);
    }

    // ── PAN Hashing ───────────────────────────────────────────────────────────

    /** Account digits of BaaS card numbers; a field so a test can make them repeat (never a seeded RNG in production). */
    java.util.random.RandomGenerator numberRandom = new java.security.SecureRandom();

    /**
     * A BaaS card number, 16 digits: the product's BIN, random account digits from a SecureRandom, the Luhn check
     * digit (2.1). It had no check digit, so terminals and networks refuse it, and a collision was a 500; now a
     * number whose pan_hash already exists is drawn again. Random, not a sequence (commit security review):
     * sequential numbers let whoever holds one card enumerate its neighbours — a BIN attack's first step.
     */
    String nextCardNumber(String bin) {
        if (bin == null || bin.isEmpty() || bin.length() > 12 || !bin.chars().allMatch(Character::isDigit)) {
            throw CbaException.badRequest("INVALID_PRODUCT_BIN", "Card product BIN must be 1–12 digits");
        }
        for (int attempt = 0; attempt < 100; attempt++) {
            String pan = Luhn.randomCardNumber(bin, 16, numberRandom);
            if (!cardRepository.existsByPanHash(hashPan(pan))) return pan;
        }
        throw CbaException.conflict("CARD_NUMBER_RANGE_EXHAUSTED", "No free card number found under BIN " + bin);
    }

    public String hashPan(String pan) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(panHmacKey.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] hash = mac.doFinal(pan.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new IllegalStateException("PAN hashing failed", e);
        }
    }
}
