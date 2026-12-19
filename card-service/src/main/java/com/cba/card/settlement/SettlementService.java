package com.cba.card.settlement;

import com.cba.card.common.BankTime;
import com.cba.card.auth.AuthorizationLog;
import com.cba.card.auth.AuthorizationLogRepository;
import com.cba.card.auth.CardAuthorizationService;
import com.cba.card.auth.CardCountry;
import com.cba.card.card.Card;
import com.cba.card.card.CardType;
import com.cba.card.common.CbaException;
import com.cba.card.interchange.InterchangeQualificationEngine;
import com.cba.card.interchange.IssuerCharges;
import com.cba.card.interchange.Schemes;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Currency;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Settlement service — the day's batch of approved card transactions and their clearing.
 *
 * <p>Flow (backlog 15a — clearing posts to the GL):
 * <ol>
 *   <li>Every approval that reserved funds adds an item, in the approval's transaction
 *       ({@link #addAuthorization}): a debit-card purchase (0100) is PENDING; a single-message debit
 *       (0200) and a prepaid approval are already completed, so they start SETTLED</li>
 *   <li>Batch close (scheduled nightly, or manual) clears each PENDING debit item on the backend:
 *       its hold becomes a debit and DR deposit / CR 2300 Card Scheme Settlement Payable posts. A
 *       refusal (e.g. a late presentment that no longer has the funds) is FAILED with the reason —
 *       never force-posted. The batch ends CLOSED, which the nightly file export picks up. If the
 *       backend can't be reached the batch stays OPEN and the next close retries (clearing is
 *       idempotent on the backend)</li>
 *   <li>A reversal marks its item REVERSED ({@link #markReversed})</li>
 * </ol>
 * Each item is cleared in its own short transaction, with no transaction held across the backend
 * call, and is re-read before its outcome is written: an item a reversal (or a second close) changed
 * meanwhile is left as that change made it ({@code @Version} catches a simultaneous write).
 *
 * <p>There is no scheme clearing-file intake yet: the batch close presents each purchase at its
 * authorized amount (user decision 1a, backlog 15). Interchange and scheme fees (backlog 15b) are
 * quoted when an item is claimed and posted in the capture's journal; the item keeps the figures the
 * backend posted and what the bank owes the scheme for it ({@code glNet}). A batch becomes SETTLED
 * when the schemes' settlement reports for its date are recorded ({@link SchemeSettlementService}).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SettlementService {

    private final SettlementBatchRepository batchRepository;
    private final SettlementItemRepository  itemRepository;
    private final SettlementRefundRepository refundRepository;
    private final AuthorizationLogRepository authLogRepository;
    private final BackendClearingClient     clearingClient;
    private final PlatformTransactionManager transactionManager;
    private final InterchangeQualificationEngine interchangeEngine;
    private final com.cba.card.wallet.PrepaidWalletRepository walletRepository;

    @Value("${card.settlement.auth-expiry-days:7}")
    private int authExpiryDays;

    // ── Batch Management ──────────────────────────────────────────────────────

    /**
     * Opens (or retrieves the existing open) settlement batch for today. Every approval calls this, so
     * the batch is created with {@code ON CONFLICT DO NOTHING} against the one-OPEN-batch-per-date index:
     * two first approvals of the day share one batch instead of creating two.
     */
    @Transactional
    public SettlementBatch openOrGetTodaysBatch() {
        LocalDate today = BankTime.today();
        return batchRepository.findBySettlementDateAndStatus(today, SettlementBatchStatus.OPEN)
                .orElseGet(() -> {
                    batchRepository.insertOpenBatchIfAbsent(today);
                    SettlementBatch batch = batchRepository.findBySettlementDateAndStatus(today, SettlementBatchStatus.OPEN)
                            .orElseThrow(() -> new IllegalStateException("No OPEN settlement batch for " + today));
                    log.info("Opened settlement batch {} for {}", batch.getBatchRef(), today);
                    return batch;
                });
    }

    /**
     * Records an approval that reserved funds, in the approval's own transaction — so an approval
     * never exists without the item that will clear it.
     *
     * @param holdReference the backend hold (debit purchase) or single-message debit; null for prepaid
     * @param completed     true when the approval already moved the money (0200 debit, prepaid wallet)
     */
    @Transactional
    public SettlementItem addAuthorization(AuthorizationLog auth, Card card, String holdReference, boolean completed) {
        return addAuthorization(auth, card, holdReference, completed, null);
    }

    /**
     * As {@link #addAuthorization(AuthorizationLog, Card, String, boolean)}, with the interchange and scheme
     * fees the backend posted with a completed debit (0200; major units, null = none).
     */
    @Transactional
    public SettlementItem addAuthorization(AuthorizationLog auth, Card card, String holdReference, boolean completed,
                                           IssuerCharges posted) {
        SettlementItem item = new SettlementItem();
        item.setScheme(Schemes.normalize(auth.getScheme()));
        item.setAuthorizationLogId(auth.getId());
        // The card's side: DE6/DE51 when the transaction was in a foreign currency (backlog 17, D4a — the
        // scheme settles in the billing currency), else DE4/DE49.
        item.setAmount(auth.cardAmount());
        item.setCurrencyCode(auth.cardCurrencyCode());
        item.setCardId(card.getId());
        item.setCardType(card.getCardType().name());
        item.setAccountId(card.getCardType() == CardType.DEBIT ? card.getLinkedEntityId() : null);
        item.setHoldReference(holdReference);
        item.setStatus(completed ? "SETTLED" : "PENDING");
        item.setClearedAt(completed ? OffsetDateTime.now() : null);
        Currency currency = CardAuthorizationService.currency(item.getCurrencyCode());
        if (completed && movesGl(item) && currency != null && item.getAmount() != null) {
            applyPosted(item, posted, currency);   // a 0200 debit: already on the backend, with its fees
            if (posted != null) applySplit(item, posted, currency);
        }
        SettlementItem saved = addItem(item);
        if (item.getGlNet() != null) {
            recordInterchange(item, posted == null ? IssuerCharges.none(item.getScheme()) : posted, currency);
        }
        return saved;
    }

    /**
     * A refund of a cleared (or completed) debit or of cleared prepaid spend, as the backend posted it: what it
     * took back from the scheme counts in the scheme settlement of the day it happened. Any number per item
     * (backlog 15d, decision D1a) — each is its own {@link SettlementRefund}, keyed by the reversal reference
     * the backend refunded under, so recording a retried reversal again changes nothing. Nothing for an item
     * that never moved the GL.
     *
     * @param reversalReference the backend's key for this refund (debit {@code reversalReference}, prepaid
     *                          {@code refundReference})
     * @param refundMinor       the refunded amount (minor units of the item's currency)
     * @param reversed          interchange and fees the backend reversed for this refund (major units)
     */
    @Transactional
    public void recordRefund(UUID authLogId, String reversalReference, BigDecimal refundMinor, IssuerCharges reversed) {
        if (authLogId == null || reversalReference == null || refundMinor == null || refundMinor.signum() <= 0) return;
        SettlementItem item = itemRepository.findByAuthorizationLogIdForUpdate(authLogId).orElse(null);
        if (item == null || item.getGlNet() == null) return;
        if (refundRepository.findByReversalReference(reversalReference).isPresent()) return;   // already recorded
        Currency currency = CardAuthorizationService.currency(item.getCurrencyCode());
        if (currency == null) return;
        IssuerCharges r = reversed == null ? IssuerCharges.none(item.getScheme()) : reversed;
        BigDecimal interchange = toMinor(r.interchange(), currency);
        BigDecimal fee = toMinor(r.schemeFee(), currency);
        SettlementRefund refund = new SettlementRefund();
        refund.setItem(item);
        refund.setReversalReference(reversalReference);
        refund.setAmountMinor(refundMinor);
        refund.setInterchangeReversed(interchange);
        refund.setSchemeFeeReversed(fee);
        refund.setRefundGlNet(new IssuerCharges(item.getScheme(), interchange, item.getInterchangeDirection(), fee, null)
                .owedToScheme(refundMinor).negate());
        refund.setRefundSettlementDate(BankTime.today());
        refundRepository.save(refund);
        item.setRefundedAmount((item.getRefundedAmount() == null ? BigDecimal.ZERO : item.getRefundedAmount()).add(refundMinor));
        itemRepository.save(item);
    }

    /**
     * An item that clears on the backend (and so moves the GL): a debit-card purchase against its account hold,
     * or prepaid spend (backlog 15c) — the wallet decrement was its hold; clearing posts DR 2500 / CR 2300.
     */
    private static boolean movesGl(SettlementItem item) {
        if (item.getHoldReference() == null) return false;
        if (isPrepaid(item)) return true;
        return CardType.DEBIT.name().equals(item.getCardType()) && item.getAccountId() != null;
    }

    private static boolean isPrepaid(SettlementItem item) {
        return CardType.PREPAID.name().equals(item.getCardType());
    }

    /** Stores the figures the backend posted (minor units) and what the bank now owes the scheme for the item. */
    private static void applyPosted(SettlementItem item, IssuerCharges posted, Currency currency) {
        IssuerCharges p = posted == null ? IssuerCharges.none(item.getScheme()) : posted;
        BigDecimal interchange = toMinor(p.interchange(), currency);
        BigDecimal fee = toMinor(p.schemeFee(), currency);
        item.setInterchangeAmount(interchange);
        item.setInterchangeDirection(interchange.signum() > 0 ? p.direction() : null);
        item.setSchemeFeeAmount(fee);
        item.setGlNet(new IssuerCharges(item.getScheme(), interchange, item.getInterchangeDirection(), fee, null)
                .owedToScheme(item.getAmount()));
    }

    /** The item's stored figures (minor units) as charges in major units. */
    private static IssuerCharges storedCharges(SettlementItem item, Currency currency) {
        return new IssuerCharges(item.getScheme(), toMajor(item.getInterchangeAmount(), currency),
                item.getInterchangeDirection(), toMajor(item.getSchemeFeeAmount(), currency), "STORED");
    }

    private static BigDecimal toMinor(BigDecimal major, Currency currency) {
        return major == null ? BigDecimal.ZERO : major.movePointRight(Math.max(currency.getDefaultFractionDigits(), 0));
    }

    private static BigDecimal toMajor(BigDecimal minor, Currency currency) {
        return minor == null ? BigDecimal.ZERO : CardAuthorizationService.toMajorUnits(minor, currency);
    }

    /** interchange_log row for a cleared item — an audit record; never blocks clearing. */
    private void recordInterchange(SettlementItem item, IssuerCharges charges, Currency currency) {
        if (currency == null) return;
        try {
            interchangeEngine.record(item.getAuthorizationLogId(), item.getId(), charges,
                    toMajor(item.getAmount(), currency), currency.getCurrencyCode());
        } catch (RuntimeException e) {
            log.warn("interchange_log not written for settlement item {}: {}", item.getId(), e.getMessage());
        }
    }

    /** Adds a PENDING item for an authorization log entry (manual/legacy path). */
    @Transactional
    public SettlementItem addToCurrentBatch(UUID authLogId, BigDecimal amount, String currencyCode) {
        SettlementItem item = new SettlementItem();
        item.setAuthorizationLogId(authLogId);
        item.setAmount(amount);
        item.setCurrencyCode(currencyCode);
        item.setStatus("PENDING");
        return addItem(item);
    }

    /** Saves the item and adds it to the batch totals in one UPDATE (no version conflict between approvals). */
    private SettlementItem addItem(SettlementItem item) {
        SettlementBatch batch = openOrGetTodaysBatch();
        item.setBatch(batch);
        SettlementItem saved = itemRepository.save(item);
        batchRepository.addToTotals(batch.getId(), item.getAmount());
        return saved;
    }

    /**
     * A partial reversal of a purchase not yet cleared: lower the amount batch close will clear (the
     * backend's partial capture then frees the rest of the hold). False when the item isn't PENDING —
     * already cleared or completed — so the caller refunds instead.
     */
    @Transactional
    public PendingReduction reducePendingItem(UUID authLogId, BigDecimal reversalMinor) {
        if (authLogId == null || reversalMinor == null) return PendingReduction.NOT_PENDING;
        SettlementItem item = itemRepository.findByAuthorizationLogIdForUpdate(authLogId).orElse(null);
        if (item == null || item.getAmount() == null) return PendingReduction.NOT_PENDING;
        // Being cleared right now: the backend may be capturing the original amount. Don't touch it —
        // the caller answers "try again", and the retry refunds the cleared debit on the backend.
        if (CLEARING.equals(item.getStatus())) return PendingReduction.IN_CLEARING;
        if (!"PENDING".equals(item.getStatus())) return PendingReduction.NOT_PENDING;
        BigDecimal rest = item.getAmount().subtract(reversalMinor);
        if (rest.signum() < 0) return PendingReduction.EXCEEDS;   // earlier partial reversals left less than this
        if (rest.signum() == 0) {
            // Earlier partial reversals plus this one take all of it: nothing will clear, so the caller
            // releases the hold (rolled back with the reversal if that fails).
            item.setStatus("REVERSED");
            itemRepository.save(item);
            return PendingReduction.EMPTIED;
        }
        item.setAmount(rest);
        itemRepository.save(item);   // @Version: a close that read the item before this can't move it to CLEARING
        return PendingReduction.REDUCED;
    }

    /** Outcome of {@link #reducePendingItem}. */
    public enum PendingReduction {
        /** The item was PENDING: its amount dropped (the hold stays for the rest). */
        REDUCED,
        /** The item is being cleared at this moment: retry the reversal. */
        IN_CLEARING,
        /** The reversal takes all that was left: the item is REVERSED and the caller releases the hold. */
        EMPTIED,
        /** More than is left after earlier partial reversals: refused, nothing changed. */
        EXCEEDS,
        /** No PENDING item (already cleared, completed, or none): release / refund on the backend. */
        NOT_PENDING
    }

    /** In-flight clearing: set before the backend capture call, so a partial reversal can't race it. */
    static final String CLEARING = "CLEARING";

    /**
     * The approval is being reversed in full: its item no longer settles. Runs in the reversal's
     * transaction <em>before</em> the backend hold is released, with the row locked until the reversal
     * commits — so a batch close can't claim (and capture) it in between. If the reversal then fails
     * (backend unreachable / refused) it rolls back and the item is PENDING (or SETTLED) again. An item
     * being cleared at this moment is left alone: the caller answers "try again". Batch totals keep the
     * submitted figures.
     */
    @Transactional
    public ItemReversal markReversed(UUID authLogId) {
        if (authLogId == null) return ItemReversal.NONE;
        SettlementItem item = itemRepository.findByAuthorizationLogIdForUpdate(authLogId).orElse(null);
        if (item == null) return ItemReversal.NONE;
        if (CLEARING.equals(item.getStatus())) return ItemReversal.IN_CLEARING;
        if (!Set.of("PENDING", "SETTLED").contains(item.getStatus())) return ItemReversal.NONE;
        item.setStatus("REVERSED");
        itemRepository.save(item);
        return ItemReversal.MARKED;
    }

    /**
     * A reversal of a prepaid approval (backlog 15c), in the reversal's transaction with the item locked until it
     * commits (so a batch close can't claim it in between):
     * <ul>
     *   <li>PENDING — not cleared yet: a full reversal marks it REVERSED, a partial one lowers it. The caller gives
     *       the wallet back; nothing is on the backend.</li>
     *   <li>SETTLED and cleared (GL posted) — the caller must refund on the backend first ({@code CLEARED}, with the
     *       clearing reference); a full reversal marks it REVERSED here (undone if the refund fails).</li>
     *   <li>CLEARING — being cleared right now: the caller answers "try again".</li>
     *   <li>FAILED after expiry — its wallet decrement was already given back: the caller must not give it again.</li>
     * </ul>
     */
    @Transactional
    public PrepaidItemReversal reversePrepaidItem(UUID authLogId, BigDecimal reversalMinor, boolean full) {
        SettlementItem item = authLogId == null ? null : itemRepository.findByAuthorizationLogIdForUpdate(authLogId).orElse(null);
        if (item == null) return new PrepaidItemReversal(PrepaidItemReversal.Outcome.NONE, null);
        String status = item.getStatus();
        if (CLEARING.equals(status)) return new PrepaidItemReversal(PrepaidItemReversal.Outcome.IN_CLEARING, null);
        if ("FAILED".equals(status) && "NOT_CLEARED_BEFORE_EXPIRY".equals(item.getFailureReason())) {
            return new PrepaidItemReversal(PrepaidItemReversal.Outcome.ALREADY_RETURNED, null);
        }
        if ("REVERSED".equals(status)) {
            // Reversed in full already (or emptied by partial reversals): nothing more to give back.
            return new PrepaidItemReversal(PrepaidItemReversal.Outcome.EXCEEDS, null);
        }
        if ("PENDING".equals(status)) {
            // Measured against what is left, full reversal or not: earlier partial reversals already gave part back.
            BigDecimal rest = reversalMinor == null ? BigDecimal.ZERO : item.getAmount().subtract(reversalMinor);
            if (rest.signum() < 0) return new PrepaidItemReversal(PrepaidItemReversal.Outcome.EXCEEDS, null);
            if (rest.signum() <= 0) {
                item.setStatus("REVERSED");
            } else {
                item.setAmount(rest);
            }
            itemRepository.save(item);
            return new PrepaidItemReversal(PrepaidItemReversal.Outcome.NOT_CLEARED, null);
        }
        if ("SETTLED".equals(status) && item.getGlNet() != null) {
            if (full) {
                item.setStatus("REVERSED");
                itemRepository.save(item);
            }
            return new PrepaidItemReversal(PrepaidItemReversal.Outcome.CLEARED, item.getHoldReference());
        }
        if ("SETTLED".equals(status) && full) {   // settled before prepaid posted to the GL: nothing on the backend
            item.setStatus("REVERSED");
            itemRepository.save(item);
        }
        return new PrepaidItemReversal(PrepaidItemReversal.Outcome.NONE, null);
    }

    /** Outcome of {@link #reversePrepaidItem}; {@code clearingReference} set for CLEARED. */
    public record PrepaidItemReversal(Outcome outcome, String clearingReference) {
        /** EXCEEDS: more than is left to give back (earlier reversals took it) — refused, nothing changed. */
        public enum Outcome { NOT_CLEARED, CLEARED, IN_CLEARING, ALREADY_RETURNED, EXCEEDS, NONE }
    }

    /** Outcome of {@link #markReversed}. */
    public enum ItemReversal {
        /** The item is now REVERSED (rolls back with the reversal if that fails). */
        MARKED,
        /** The item is being cleared at this moment: retry the reversal. */
        IN_CLEARING,
        /** No item to reverse (none, FAILED, or already REVERSED). */
        NONE
    }

    /**
     * Closes a batch: clears each PENDING item (backend capture for debit cards), then marks the
     * batch CLOSED for the file export. Items the backend refuses are FAILED with its reason. If
     * the backend can't be reached for any item, the batch stays OPEN and a later close retries.
     * Not one transaction: each item is cleared and written on its own (see the class comment).
     */
    public SettlementBatch closeBatch(UUID batchId) {
        SettlementBatch batch = findBatchById(batchId);
        if (batch.getStatus() != SettlementBatchStatus.OPEN) {
            throw CbaException.badRequest("INVALID_STATE",
                    "Only OPEN batches can be closed. Current status: " + batch.getStatus());
        }

        // CLEARING items are retried too: an earlier close may have died (or lost the backend's answer)
        // mid-capture; the backend capture is idempotent.
        List<SettlementItem> pending = itemRepository.findByBatch(batch).stream()
                .filter(item -> "PENDING".equals(item.getStatus()) || CLEARING.equals(item.getStatus()))
                .toList();
        int unreachable = 0;
        for (SettlementItem item : pending) {
            try {
                if (!clear(item)) unreachable++;
            } catch (org.springframework.dao.OptimisticLockingFailureException e) {
                // Changed at the same moment (a reversal, or a second close): that change stands.
                log.info("Settlement item {} changed while being cleared; left as it is", item.getId());
            }
        }
        if (unreachable > 0) {
            log.warn("Batch {} left OPEN: {} items could not reach the backend; the next close retries",
                    batch.getBatchRef(), unreachable);
            return batch;
        }

        return new TransactionTemplate(transactionManager).execute(status -> {
            SettlementBatch fresh = findBatchById(batchId);
            if (fresh.getStatus() != SettlementBatchStatus.OPEN) return fresh;   // closed meanwhile
            // Another close may be capturing an item right now (this close saw its claim as "changed"):
            // the batch closes only once nothing in it is PENDING or CLEARING, or the export would miss it.
            long unresolved = itemRepository.countByBatchAndStatusIn(fresh, List.of("PENDING", CLEARING));
            if (unresolved > 0) {
                log.info("Batch {} left OPEN: {} items still pending or being cleared", fresh.getBatchRef(), unresolved);
                return fresh;
            }
            fresh.setStatus(SettlementBatchStatus.CLOSED);
            fresh.setClosedAt(OffsetDateTime.now());
            SettlementBatch closed = batchRepository.save(fresh);
            log.info("Closed batch {}: {} items, total={}",
                    closed.getBatchRef(), closed.getItemCount(), closed.getTotalAmount());
            return closed;
        });
    }

    /**
     * Clears one PENDING item: the backend call runs outside any transaction, then the outcome is
     * written only if the item is unchanged since it was read. True when resolved (SETTLED, FAILED, or
     * changed by someone else), false when the backend couldn't be reached and it stays PENDING.
     */
    private boolean clear(SettlementItem read) {
        // Claim the item first (PENDING → CLEARING, version-checked): from here a partial reversal waits
        // for the outcome instead of lowering an amount the backend may already be capturing.
        SettlementItem item = claim(read);
        if (item == null) return true;   // changed meanwhile (reversed / cleared by another close)
        String status;
        String reason = null;
        BackendClearingClient.Result result = null;
        Currency currency = CardAuthorizationService.currency(item.getCurrencyCode());
        if (!movesGl(item)) {
            status = "SETTLED";   // nothing to clear on the backend (prepaid, or recorded without a hold)
        } else if (currency == null || item.getAmount() == null) {
            status = "FAILED";
            reason = "UNKNOWN_CURRENCY";
        } else {
            // The figures quoted at the claim (a retried close reuses them, so the backend's idempotent
            // repeat sees the same request).
            BigDecimal major = CardAuthorizationService.toMajorUnits(item.getAmount(), currency);
            if (isPrepaid(item)) {
                // Prepaid spend: DR 2500 / CR 2300 with the same interchange and fees (backlog 15c, D5a).
                BackendClearingClient.PrepaidPost post = clearingClient.prepaidClearing(item.getHoldReference(),
                        item.getCardId(), major, currency.getCurrencyCode(), storedCharges(item, currency));
                result = post == null ? null : post.asClearing();
            } else {
                result = clearingClient.capture(item.getAccountId(), item.getHoldReference(), major,
                        currency.getCurrencyCode(), storedCharges(item, currency));
            }
            if (result == null) return false;
            status = result.approved() ? "SETTLED" : "FAILED";
            reason = result.approved() ? null : result.reason();
        }
        SettlementItem recorded = record(item, status, reason, result, currency);
        if (recorded != null && recorded.getGlNet() != null) {
            recordInterchange(recorded, result.posted(recorded.getScheme()), currency);
        }
        return true;
    }

    /**
     * Moves an item to CLEARING in its own transaction if it is unchanged since it was read (still PENDING,
     * or CLEARING from an interrupted close). Null when it changed — the other change stands. A backend
     * that can't be reached leaves it CLEARING: the capture may have committed, so only a retried
     * capture (idempotent) may resolve it — never a local amount change.
     */
    private SettlementItem claim(SettlementItem read) {
        return new TransactionTemplate(transactionManager).execute(tx -> {
            SettlementItem item = itemRepository.findByIdForUpdate(read.getId()).orElse(null);
            if (item == null || !Objects.equals(item.getVersion(), read.getVersion())
                    || !("PENDING".equals(item.getStatus()) || CLEARING.equals(item.getStatus()))) {
                log.info("Settlement item {} changed before clearing; left {}", read.getId(),
                        item == null ? "missing" : item.getStatus());
                return null;
            }
            if (item.getClaimedAt() == null) item.setClaimedAt(OffsetDateTime.now());   // first claim only
            item.setStatus(CLEARING);
            if (movesGl(item) && item.getInterchangeAmount() == null) {
                quoteCharges(item);
            }
            itemRepository.save(item);
            return item;
        });
    }

    /**
     * Interchange and scheme fees for an item about to be cleared (backlog 15b), stored in minor units —
     * with the cross-border and currency-conversion parts (15d): the authorization's DE19 against the card's
     * home country (none stored, as before V20 → country unknown: no cross-border fee, item flagged) and its
     * DE49 against the item's (card) currency.
     */
    private void quoteCharges(SettlementItem item) {
        Currency currency = CardAuthorizationService.currency(item.getCurrencyCode());
        if (currency == null || item.getAmount() == null) return;
        AuthorizationLog auth = item.getAuthorizationLogId() == null ? null
                : authLogRepository.findById(item.getAuthorizationLogId()).orElse(null);
        CardType cardType = isPrepaid(item) ? CardType.PREPAID : CardType.DEBIT;
        IssuerCharges quoted = null;
        if (auth != null) {
            CardCountry country = interchangeEngine.countryOf(item.getCardId(), auth.getAcquiringCountry());
            quoted = interchangeEngine.quote(item.getScheme(), cardType,
                    auth.getProcessingCode(), auth.getEntryMode(), auth.getMcc(),
                    CardAuthorizationService.toMajorUnits(item.getAmount(), currency), currency,
                    country == null ? CardCountry.UNKNOWN : country,
                    CardAuthorizationService.currency(auth.getCurrencyCode()));
        }
        IssuerCharges q = quoted == null ? IssuerCharges.none(item.getScheme()) : quoted;
        item.setInterchangeAmount(toMinor(q.interchange(), currency));
        item.setInterchangeDirection(q.interchange().signum() > 0 ? q.direction() : null);
        item.setSchemeFeeAmount(toMinor(q.schemeFee(), currency));
        applySplit(item, q, currency);
    }

    /** The cross-border / currency-conversion parts of the item's scheme fee (minor units) and the country flag. */
    private static void applySplit(SettlementItem item, IssuerCharges charges, Currency currency) {
        item.setCrossBorderFee(toMinor(charges.crossBorderFee(), currency));
        item.setCurrencyFee(toMinor(charges.currencyFee(), currency));
        item.setCountryUnknown(charges.countryUnknown());
    }

    /**
     * Writes a clearing outcome in its own transaction, unless the item changed since it was claimed. A
     * cleared debit takes the figures the backend posted (authoritative) and what the bank owes the scheme
     * for it. Returns the written item, or null when it was left alone.
     */
    private SettlementItem record(SettlementItem read, String status, String reason,
                                  BackendClearingClient.Result result, Currency currency) {
        return new TransactionTemplate(transactionManager).execute(tx -> {
            SettlementItem item = itemRepository.findByIdForUpdate(read.getId()).orElse(null);
            if (item == null || !CLEARING.equals(item.getStatus()) || !Objects.equals(item.getVersion(), read.getVersion())) {
                log.info("Settlement item {} changed while being cleared; left {}", read.getId(),
                        item == null ? "missing" : item.getStatus());
                return null;
            }
            item.setStatus(status);
            item.setFailureReason(reason);
            if ("SETTLED".equals(status)) {
                item.setClearedAt(OffsetDateTime.now());
                if (result != null && movesGl(item) && currency != null) {
                    BigDecimal quotedFee = item.getSchemeFeeAmount();
                    applyPosted(item, result.posted(item.getScheme()), currency);
                    if (quotedFee != null && quotedFee.compareTo(item.getSchemeFeeAmount()) != 0) {
                        // The backend posted other fees than quoted: our split no longer adds up to them.
                        log.warn("Settlement item {}: backend posted scheme fee {} ≠ quoted {} — fee split dropped",
                                item.getId(), item.getSchemeFeeAmount(), quotedFee);
                        item.setCrossBorderFee(null);
                        item.setCurrencyFee(null);
                    }
                }
            }
            itemRepository.save(item);
            if (reason != null) {
                log.warn("Clearing refused for settlement item {} (hold {}): {}", item.getId(), item.getHoldReference(), reason);
            }
            return item;
        });
    }

    /**
     * Nightly batch close (default 23:57, before the 23:58 file export): every OPEN batch up to
     * today, so a batch left open because the backend was unreachable is retried.
     */
    @Scheduled(cron = "${card.settlement.close-cron:0 57 23 * * *}", zone = "${app.bank.time-zone:Africa/Lagos}")
    public void closeOpenBatches() {
        for (SettlementBatch batch : batchRepository.findByStatusAndSettlementDateLessThanEqual(
                SettlementBatchStatus.OPEN, BankTime.today())) {
            try {
                closeBatch(batch.getId());
            } catch (Exception e) {
                log.error("Closing batch {} failed: {}", batch.getBatchRef(), e.getMessage());
            }
        }
    }

    // ── Queries ───────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public SettlementBatch findBatchById(UUID id) {
        return batchRepository.findById(id)
                .orElseThrow(() -> CbaException.notFound("SETTLEMENT_BATCH_NOT_FOUND",
                        "Settlement batch not found: " + id));
    }

    @Transactional(readOnly = true)
    public List<SettlementBatch> listBatches(LocalDate date) {
        if (date != null) {
            return batchRepository.findBySettlementDateOrderByOpenedAtDesc(date);
        }
        return batchRepository.findAll();
    }

    @Transactional(readOnly = true)
    public List<SettlementItem> getItems(UUID batchId) {
        SettlementBatch batch = findBatchById(batchId);
        return itemRepository.findByBatch(batch);
    }

    // ── Nightly CoB — Expire Unmatched Authorizations ─────────────────────────

    /**
     * Runs nightly at 23:58 — marks FAILED any item still PENDING after
     * {@code card.settlement.auth-expiry-days} (default 7): it could not be cleared that long
     * (backend unreachable at every close). Its backend hold has expired by then and stopped
     * reserving funds; clearing it later would be a late presentment, decided by operations.
     */
    @Scheduled(cron = "0 58 23 * * *", zone = "${app.bank.time-zone:Africa/Lagos}")
    @Transactional
    public void expireUnmatchedAuthorizations() {
        OffsetDateTime cutoff = OffsetDateTime.now().minusDays(authExpiryDays);
        List<SettlementItem> expired = itemRepository.findExpiredPendingItems(cutoff);

        if (expired.isEmpty()) return;

        expired.forEach(item -> {
            item.setStatus("FAILED");
            item.setFailureReason("NOT_CLEARED_BEFORE_EXPIRY");
            // A debit hold expires and stops reserving funds; a prepaid wallet decrement is given back the
            // same way (backlog 15c) — clearing later would be a late presentment, decided by operations.
            if (isPrepaid(item) && item.getCardId() != null && item.getAmount() != null) {
                Currency currency = CardAuthorizationService.currency(item.getCurrencyCode());
                if (currency != null) {
                    BigDecimal back = CardAuthorizationService.toMajorUnits(item.getAmount(), currency);
                    walletRepository.findByCardIdForUpdate(item.getCardId()).ifPresent(w -> {
                        w.setBalance(w.getBalance().add(back));
                        walletRepository.save(w);
                    });
                }
            }
        });
        itemRepository.saveAll(expired);
        log.info("CoB: expired {} unmatched settlement items older than {} days",
                expired.size(), authExpiryDays);
    }
}
