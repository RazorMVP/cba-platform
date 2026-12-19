package com.cba.openbanking;

import com.cba.account.Account;
import com.cba.account.AccountRepository;
import com.cba.account.AccountService;
import com.cba.account.TransactionRepository;
import com.cba.common.exception.CbaException;
import com.cba.common.money.CurrencyCodes;
import com.cba.config.CustomerAccess;
import com.cba.openbanking.card.CardAccountAdapter;
import com.cba.openbanking.card.CardServiceClient;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * FAPI 2.0 compliant Account Information Service Provider (AISP) endpoints.
 * Base path: /open-banking/v3.1/aisp
 *
 * <p>Card accounts (from card-service) are merged into bank accounts. If card-service
 * is unavailable, responses degrade gracefully — bank accounts are always returned.
 *
 * <p>A CUSTOMER reads their own data. A TPP ({@code API_CLIENT}, partner API key) names its consent
 * in {@code x-consent-id}; the customer is the consent's, and each resource needs the consent's scope
 * for it ({@code accounts_read} / {@code balances_read} / {@code transactions_read} for bank accounts,
 * {@code card_read} / {@code card_balances_read} / {@code card_transactions_read} for cards).
 */
@RestController
@RequestMapping("/open-banking/v3.1/aisp")
@RequiredArgsConstructor
@Tag(name = "Open Banking — AISP", description = "UK Open Banking v3.1 Account Information")
@SecurityRequirement(name = "oauth2")
public class AccountInfoController {

    private final AccountRepository     accountRepository;
    private final TransactionRepository transactionRepository;
    private final CardServiceClient     cardServiceClient;
    private final CustomerAccess        customerAccess;
    private final ConsentService        consentService;
    private final AccountService        accountService;

    static final String CONSENT_HEADER = "x-consent-id";
    static final int TRANSACTIONS_PAGE_SIZE = 100;
    /** Bounds used when the TPP gives no booking-date range (both inclusive). */
    private static final Instant EARLIEST = Instant.EPOCH;
    private static final Instant LATEST = Instant.parse("9999-12-31T23:59:59Z");

    // ── GET /accounts ─────────────────────────────────────────────────────────

    @GetMapping("/accounts")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'API_CLIENT')")
    @Operation(summary = "List accounts and cards for the authenticated customer (AISP)")
    public ResponseEntity<Map<String, Object>> getAccounts(
            @RequestHeader(value = "x-fapi-interaction-id", required = false) String interactionId,
            @RequestHeader(value = CONSENT_HEADER, required = false) String consentId) {

        Reader reader = reader(consentId, ConsentScope.ACCOUNTS_READ, ConsentScope.CARD_READ);
        UUID customerId = reader.customerId();

        // 1. Bank accounts (monolith)
        List<Account> accounts = reader.may(ConsentScope.ACCOUNTS_READ)
                ? accountRepository.findByCustomerIdOrderByAccountNumberAsc(customerId)
                : List.of();
        List<Map<String, Object>> accountData = new ArrayList<>(accounts.stream()
                .map(a -> Map.<String, Object>of(
                        "AccountId",   a.getId().toString(),
                        "AccountNumber", maskAccountNumber(a.getAccountNumber()),
                        "AccountType", a.getAccountType().name(),
                        "AccountSubType", "CurrentAccount",
                        "Status",      a.getStatus().name(),
                        "Currency",    a.getCurrencyCode()
                )).toList());

        // 2. Cards (card-service) — merged in; silently omitted if card-service is down
        List<CardServiceClient.CardDto> cards = reader.may(ConsentScope.CARD_READ)
                ? cardServiceClient.getCardsForCustomer(customerId)
                : List.of();
        cards.stream()
                .filter(c -> "ACTIVE".equals(c.status()) || "ISSUED".equals(c.status()))
                .map(c -> CardAccountAdapter.toObAccount(c, cardCurrency(c)))
                .forEach(accountData::add);

        return ResponseEntity.ok(Map.of(
                "Data",  Map.of("Account", accountData),
                "Meta",  Map.of("TotalPages", 1, "TotalCount", accountData.size()),
                "Links", Map.of("Self", "/open-banking/v3.1/aisp/accounts")));
    }

    // ── GET /accounts/{accountId}/balances ────────────────────────────────────

    @GetMapping("/accounts/{accountId}/balances")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'API_CLIENT')")
    @Operation(summary = "Get balance for an account or card (AISP)",
            description = "Amounts are ISO 4217 alphabetic codes with major units, unsigned; the sign is "
                    + "CreditDebitIndicator. A bank account has two: InterimBooked (ledger) and InterimAvailable "
                    + "(balance − active holds − floor). A card has one in its own currency (InterimAvailable, or "
                    + "CreditLine for a credit card); 503 CARD_BALANCE_UNAVAILABLE when it can't be read.")
    public ResponseEntity<Map<String, Object>> getBalances(
            @PathVariable UUID accountId,
            @RequestHeader(value = "x-fapi-interaction-id", required = false) String interactionId,
            @RequestHeader(value = CONSENT_HEADER, required = false) String consentId) {

        Reader reader = reader(consentId, ConsentScope.BALANCES_READ, ConsentScope.CARD_BALANCES_READ);
        UUID customerId = reader.customerId();

        // Try bank account first
        var bankAccount = accountRepository.findById(accountId);
        if (bankAccount.isPresent()) {
            Account account = bankAccount.get();
            enforceOwnership(account.getCustomer().getId(), customerId, accountId);
            reader.require(ConsentScope.BALANCES_READ);
            // C.3 (D4): the ledger balance (InterimBooked) and what may be spent (InterimAvailable: balance − holds
            // − floor, 0 when the account can't be debited), each unsigned with the sign in CreditDebitIndicator.
            Currency currency = CurrencyCodes.parse(account.getCurrencyCode()).orElseThrow(() ->
                    new IllegalStateException("Account " + accountId + " has no ISO 4217 currency"));
            String now = Instant.now().toString();
            return ResponseEntity.ok(wrapBalance(accountId, List.of(
                    bankBalance(accountId, "InterimBooked", account.getBalance(), currency, now),
                    bankBalance(accountId, "InterimAvailable",
                            accountService.cardFunds(accountId).availableBalance(), currency, now))));
        }

        // Fall back to card account
        var cardOpt = cardServiceClient.getCard(accountId);
        if (cardOpt.isPresent()) {
            CardServiceClient.CardDto card = cardOpt.get();
            enforceCardOwnership(card.customerId(), customerId, accountId);
            reader.require(ConsentScope.CARD_BALANCES_READ);
            // C.3 (D3): the card's own figure and currency, or 503 — never a made-up zero in an assumed currency.
            CardServiceClient.CardBalanceDto balance = cardServiceClient.getCardBalance(accountId)
                    .orElseThrow(() -> CardAccountAdapter.balanceUnavailable(accountId));
            return ResponseEntity.ok(wrapBalance(accountId, List.of(CardAccountAdapter.toObBalance(accountId, balance))));
        }

        throw CbaException.notFound("Account", accountId);
    }

    // ── GET /accounts/{accountId}/transactions ────────────────────────────────

    @GetMapping("/accounts/{accountId}/transactions")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'API_CLIENT')")
    @Operation(summary = "Get transactions or authorizations for an account or card (AISP)",
            description = "Card transactions: Amount is what the card was charged (cardholder billing amount when the "
                    + "scheme sent one), in the card's currency and major units; when the merchant's currency differs, "
                    + "CurrencyExchange carries the merchant's amount (InstructedAmount) and the rate.")
    public ResponseEntity<Map<String, Object>> getTransactions(
            @PathVariable UUID accountId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                    OffsetDateTime fromBookingDateTime,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                    OffsetDateTime toBookingDateTime,
            @RequestParam(defaultValue = "0") int page,
            @RequestHeader(value = "x-fapi-interaction-id", required = false) String interactionId,
            @RequestHeader(value = CONSENT_HEADER, required = false) String consentId) {

        if (page < 0) {
            throw CbaException.badRequest("INVALID_PARAMETER", "page must be 0 or more");
        }
        if (fromBookingDateTime != null && toBookingDateTime != null
                && fromBookingDateTime.isAfter(toBookingDateTime)) {
            throw CbaException.badRequest("INVALID_PARAMETER", "fromBookingDateTime is after toBookingDateTime");
        }
        Reader reader = reader(consentId, ConsentScope.TRANSACTIONS_READ, ConsentScope.CARD_TRANSACTIONS_READ);
        UUID customerId = reader.customerId();

        // Try bank account first
        var bankAccount = accountRepository.findById(accountId);
        if (bankAccount.isPresent()) {
            Account account = bankAccount.get();
            enforceOwnership(account.getCustomer().getId(), customerId, accountId);
            reader.require(ConsentScope.TRANSACTIONS_READ);
            // Newest first, TRANSACTIONS_PAGE_SIZE a page, within the booking-date range when one is given.
            var transactions = transactionRepository.findByAccountIdAndTransactionDateBetween(accountId,
                    fromBookingDateTime == null ? EARLIEST : fromBookingDateTime.toInstant(),
                    toBookingDateTime == null ? LATEST : toBookingDateTime.toInstant(),
                    PageRequest.of(page, TRANSACTIONS_PAGE_SIZE,
                            Sort.by(Sort.Order.desc("transactionDate"), Sort.Order.desc("id"))));
            List<Map<String, Object>> txData = transactions.getContent().stream()
                    .map(t -> Map.<String, Object>of(
                            "TransactionId",          t.getId().toString(),
                            "AccountId",              accountId.toString(),
                            "CreditDebitIndicator",   isCredit(t.getTransactionType()) ? "Credit" : "Debit",
                            "Status",                 "Booked",
                            "BookingDateTime",        t.getTransactionDate().toString(),
                            "Amount",                 Map.of("Amount", t.getAmount().toPlainString(),
                                                             "Currency", t.getCurrencyCode()),
                            "TransactionInformation", t.getDescription() != null ? t.getDescription() : ""
                    )).toList();
            return ResponseEntity.ok(wrapTransactions(accountId, txData,
                    transactions.getTotalPages(), page, fromBookingDateTime, toBookingDateTime));
        }

        // Fall back to card authorization history
        var cardOpt = cardServiceClient.getCard(accountId);
        if (cardOpt.isPresent()) {
            enforceCardOwnership(cardOpt.get().customerId(), customerId, accountId);
            reader.require(ConsentScope.CARD_TRANSACTIONS_READ);
            List<Map<String, Object>> txData = cardServiceClient
                    .getCardAuthorizations(accountId).stream()
                    .flatMap(auth -> CardAccountAdapter.toObTransaction(accountId.toString(), auth).stream())
                    .toList();
            // card-service returns the card's history in one list: one page, no date filter.
            return ResponseEntity.ok(wrapTransactions(accountId, txData, 1, 0, null, null));
        }

        throw CbaException.notFound("Account", accountId);
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    /**
     * Whose data the call reads, and under which consent. A customer's token carries their Keycloak
     * id as {@code sub}, which maps to {@code customers.keycloak_id}; no consent is involved. A TPP
     * reads only through its own usable consent (see {@link ConsentService#requireUsableConsent}),
     * which must grant at least one of {@code anyOf}; the customer is the consent's.
     */
    private Reader reader(String consentId, ConsentScope... anyOf) {
        boolean customer = SecurityContextHolder.getContext().getAuthentication() != null
                && SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
                        .anyMatch(a -> "ROLE_CUSTOMER".equals(a.getAuthority()));
        if (customer) {
            UUID customerId = customerAccess.callerCustomerId()
                    .orElseThrow(() -> CbaException.notFound("Customer", CustomerAccess.callerSubject()));
            return new Reader(customerId, null);
        }
        if (consentId == null || consentId.isBlank()) {
            throw CbaException.badRequest("CONSENT_ID_REQUIRED",
                    "TPP calls must name their consent in the " + CONSENT_HEADER + " header");
        }
        UsableConsent consent = consentService.requireUsableConsent(consentId, anyOf);
        return new Reader(consent.customerId(), consent);
    }

    /** The customer being read; {@code consent} is null for the customer themselves (every scope). */
    private record Reader(UUID customerId, UsableConsent consent) {
        boolean may(ConsentScope scope) {
            return consent == null || consent.has(scope);
        }

        void require(ConsentScope scope) {
            if (consent != null) consent.require(scope);
        }
    }

    private void enforceOwnership(UUID ownerId, UUID requestingCustomerId, UUID resourceId) {
        if (!ownerId.equals(requestingCustomerId)) {
            // Return 404 not 403 — prevents resource enumeration
            throw CbaException.notFound("Account", resourceId);
        }
    }

    private void enforceCardOwnership(UUID cardCustomerId, UUID requestingCustomerId, UUID resourceId) {
        if (cardCustomerId == null || !cardCustomerId.equals(requestingCustomerId)) {
            throw CbaException.notFound("Account", resourceId);
        }
    }

    private String maskAccountNumber(String number) {
        if (number == null || number.length() < 4) return "****";
        return "****" + number.substring(number.length() - 4);
    }

    /**
     * A card's currency for the accounts list (C.3): a debit card spends its linked account, whose currency the
     * ledger has here; a prepaid or credit card's comes from card-service (wallet, else the issue currency).
     * Null when neither can be read — the card is then listed without Currency, never with a guessed one.
     */
    private String cardCurrency(CardServiceClient.CardDto card) {
        if ("DEBIT".equals(card.cardType()) && card.linkedEntityId() != null) {
            return accountRepository.findById(card.linkedEntityId()).map(Account::getCurrencyCode).orElse(null);
        }
        return cardServiceClient.getCardBalance(card.id())
                .map(CardServiceClient.CardBalanceDto::currencyCode).orElse(null);
    }

    private static Map<String, Object> bankBalance(UUID accountId, String type, BigDecimal amount,
                                                   Currency currency, String dateTime) {
        Map<String, Object> balance = new LinkedHashMap<>();
        balance.put("AccountId",            accountId.toString());
        balance.put("Amount",               CardAccountAdapter.amount(amount.abs(), currency));
        balance.put("CreditDebitIndicator", amount.signum() < 0 ? "Debit" : "Credit");
        balance.put("Type",                 type);
        balance.put("DateTime",             dateTime);
        return balance;
    }

    private boolean isCredit(com.cba.account.TransactionType type) {
        return switch (type) {
            case DEPOSIT, TRANSFER_CREDIT, LOAN_DISBURSEMENT, INTEREST_CREDIT -> true;
            default -> false;
        };
    }

    private Map<String, Object> wrapBalance(UUID accountId, List<Map<String, Object>> balances) {
        return Map.of(
                "Data",  Map.of("Balance", balances),
                "Meta",  Map.of("TotalPages", 1),
                "Links", Map.of("Self", "/open-banking/v3.1/aisp/accounts/" + accountId + "/balances"));
    }

    /**
     * UK Open Banking v3.1 paging: Meta.TotalPages, and Links Self/First/Last plus Prev/Next where they exist.
     * Every link keeps the booking-date range the TPP asked for.
     */
    static Map<String, Object> wrapTransactions(UUID accountId, List<Map<String, Object>> txData, int totalPages,
                                                int page, OffsetDateTime from, OffsetDateTime to) {
        int pages = Math.max(totalPages, 1);
        String base = "/open-banking/v3.1/aisp/accounts/" + accountId + "/transactions";
        String range = (from == null ? "" : "&fromBookingDateTime=" + encode(from))
                + (to == null ? "" : "&toBookingDateTime=" + encode(to));
        Map<String, Object> links = new LinkedHashMap<>();
        links.put("Self", base + "?page=" + page + range);
        links.put("First", base + "?page=0" + range);
        links.put("Last", base + "?page=" + (pages - 1) + range);
        if (page > 0) {
            links.put("Prev", base + "?page=" + Math.min(page - 1, pages - 1) + range);
        }
        if (page < pages - 1) {   // never page + 1 first: page comes from the request and could be Integer.MAX_VALUE
            links.put("Next", base + "?page=" + (page + 1) + range);
        }
        return Map.of(
                "Data",  Map.of("Transaction", txData),
                "Meta",  Map.of("TotalPages", pages),
                "Links", links);
    }

    private static String encode(OffsetDateTime t) {
        return java.net.URLEncoder.encode(t.toString(), java.nio.charset.StandardCharsets.UTF_8);
    }
}
