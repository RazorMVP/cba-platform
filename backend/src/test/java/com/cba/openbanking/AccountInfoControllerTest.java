package com.cba.openbanking;

import com.cba.account.Account;
import com.cba.account.AccountRepository;
import com.cba.account.AccountService;
import com.cba.account.dto.CardFunds;
import com.cba.account.TransactionRepository;
import com.cba.common.exception.CbaException;
import com.cba.config.CustomerAccess;
import com.cba.customer.Customer;
import com.cba.openbanking.card.CardServiceClient;
import com.cba.partner.PartnerPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("AccountInfoController — AISP reads the customer's own data, or a TPP's consent")
class AccountInfoControllerTest {

    @Mock AccountRepository accountRepository;
    @Mock TransactionRepository transactionRepository;
    @Mock CardServiceClient cardServiceClient;
    @Mock CustomerAccess customerAccess;
    @Mock ConsentService consentService;
    @Mock AccountService accountService;
    @InjectMocks AccountInfoController controller;

    static final String KEYCLOAK_SUB = "8f6c1a52-0000-0000-0000-00000000000a";
    static final UUID CUSTOMER_ID = UUID.fromString("30000000-0000-0000-0000-0000000000a1");
    static final UUID ORG = UUID.fromString("50000000-0000-0000-0000-0000000000b1");
    static final String CONSENT = "ob-consent0000000001";

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private void loginCustomer() {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").subject(KEYCLOAK_SUB).build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER"))));
    }

    /** What {@code PartnerApiKeyAuthFilter} sets: principal = orgId string, no JWT. */
    private void loginTpp() {
        var auth = new UsernamePasswordAuthenticationToken(ORG.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_PARTNER_DEVELOPER"),
                        new SimpleGrantedAuthority("ROLE_API_CLIENT")));
        auth.setDetails(new PartnerPrincipal(ORG.toString(), "DEVELOPER", "SANDBOX", "BASIC", List.of()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private void consentWith(String... scopes) {
        when(consentService.requireUsableConsent(eq(CONSENT), any(ConsentScope[].class)))
                .thenReturn(new UsableConsent(CONSENT, ORG.toString(), CUSTOMER_ID, Set.of(scopes)));
    }

    private Account account(UUID owner) {
        Customer c = new Customer();
        c.setId(owner);
        Account a = new Account();
        a.setCustomer(c);
        a.setBalance(new BigDecimal("12.00"));
        a.setCurrencyCode("USD");
        return a;
    }

    @Test
    @DisplayName("CUSTOMER: sub → customers.keycloak_id → that customer's accounts and cards, no consent")
    void customer_resolvedByKeycloakId() {
        loginCustomer();
        when(customerAccess.callerCustomerId()).thenReturn(Optional.of(CUSTOMER_ID));
        when(accountRepository.findByCustomerIdOrderByAccountNumberAsc(CUSTOMER_ID)).thenReturn(List.of());

        controller.getAccounts(null, null);

        verify(accountRepository).findByCustomerIdOrderByAccountNumberAsc(CUSTOMER_ID);
        verify(cardServiceClient).getCardsForCustomer(CUSTOMER_ID);
        verifyNoInteractions(consentService);
    }

    @Test
    @DisplayName("CUSTOMER with no customer record: 404, nothing looked up")
    void customer_unknown_notFound() {
        loginCustomer();
        when(customerAccess.callerCustomerId()).thenReturn(Optional.empty());

        assertThatThrownBy(() -> controller.getAccounts(null, null))
                .isInstanceOf(CbaException.class)
                .hasFieldOrPropertyWithValue("errorCode", "CUSTOMER_NOT_FOUND");
        verifyNoInteractions(accountRepository, cardServiceClient);
    }

    @Test
    @DisplayName("TPP with an API key (no JWT): the consent's customer — this was a NullPointerException (500)")
    void tpp_readsConsentCustomer() {
        loginTpp();
        consentWith("accounts_read", "card_read");
        when(accountRepository.findByCustomerIdOrderByAccountNumberAsc(CUSTOMER_ID)).thenReturn(List.of());

        controller.getAccounts(null, CONSENT);

        verify(consentService).requireUsableConsent(CONSENT, ConsentScope.ACCOUNTS_READ, ConsentScope.CARD_READ);
        verify(accountRepository).findByCustomerIdOrderByAccountNumberAsc(CUSTOMER_ID);
        verify(cardServiceClient).getCardsForCustomer(CUSTOMER_ID);
        verifyNoInteractions(customerAccess);
    }

    @Test
    @DisplayName("TPP without x-consent-id: 400 CONSENT_ID_REQUIRED, nothing read")
    void tpp_noConsentHeader_badRequest() {
        loginTpp();

        assertThatThrownBy(() -> controller.getAccounts(null, " "))
                .isInstanceOf(CbaException.class)
                .hasFieldOrPropertyWithValue("errorCode", "CONSENT_ID_REQUIRED");
        verifyNoInteractions(consentService, accountRepository, cardServiceClient);
    }

    @Test
    @DisplayName("TPP whose consent check fails: the refusal stands, nothing read")
    void tpp_consentRefused_nothingRead() {
        loginTpp();
        when(consentService.requireUsableConsent(eq(CONSENT), any(ConsentScope[].class)))
                .thenThrow(CbaException.notFound("Consent", CONSENT));

        assertThatThrownBy(() -> controller.getAccounts(null, CONSENT))
                .hasFieldOrPropertyWithValue("errorCode", "CONSENT_NOT_FOUND");
        verifyNoInteractions(accountRepository, cardServiceClient);
    }

    @Test
    @DisplayName("TPP with accounts_read only: bank accounts, card-service not asked")
    void tpp_bankScopeOnly_noCards() {
        loginTpp();
        consentWith("accounts_read");
        when(accountRepository.findByCustomerIdOrderByAccountNumberAsc(CUSTOMER_ID)).thenReturn(List.of());

        controller.getAccounts(null, CONSENT);

        verify(accountRepository).findByCustomerIdOrderByAccountNumberAsc(CUSTOMER_ID);
        verifyNoInteractions(cardServiceClient);
    }

    @Test
    @DisplayName("TPP with card_read only: cards, bank accounts not read")
    void tpp_cardScopeOnly_noBankAccounts() {
        loginTpp();
        consentWith("card_read");

        controller.getAccounts(null, CONSENT);

        verify(cardServiceClient).getCardsForCustomer(CUSTOMER_ID);
        verifyNoInteractions(accountRepository);
    }

    @Test
    @DisplayName("TPP balance of an account that isn't the consent customer's: 404")
    void tpp_foreignAccountBalance_notFound() {
        loginTpp();
        consentWith("balances_read");
        UUID accountId = UUID.randomUUID();
        when(accountRepository.findById(accountId)).thenReturn(Optional.of(account(UUID.randomUUID())));

        assertThatThrownBy(() -> controller.getBalances(accountId, null, CONSENT))
                .hasFieldOrPropertyWithValue("errorCode", "ACCOUNT_NOT_FOUND");
    }

    @Test
    @DisplayName("TPP balance of the customer's account under a card-only consent: 403 CONSENT_SCOPE_MISSING")
    void tpp_bankBalanceWithCardScope_forbidden() {
        loginTpp();
        consentWith("card_balances_read");
        UUID accountId = UUID.randomUUID();
        when(accountRepository.findById(accountId)).thenReturn(Optional.of(account(CUSTOMER_ID)));

        assertThatThrownBy(() -> controller.getBalances(accountId, null, CONSENT))
                .hasFieldOrPropertyWithValue("errorCode", "CONSENT_SCOPE_MISSING");
    }

    @Test
    @DisplayName("TPP balance of the customer's account with balances_read: returned")
    void tpp_ownBalance_ok() {
        loginTpp();
        consentWith("balances_read");
        UUID accountId = UUID.randomUUID();
        when(accountRepository.findById(accountId)).thenReturn(Optional.of(account(CUSTOMER_ID)));
        when(accountService.cardFunds(accountId)).thenReturn(funds(accountId, "12.00"));

        assertThat(controller.getBalances(accountId, null, CONSENT).getStatusCode().value()).isEqualTo(200);
    }

    private static CardFunds funds(UUID accountId, String available) {
        return new CardFunds(accountId, "USD", new BigDecimal(available), true, null);
    }

    @Test
    @DisplayName("TPP transactions of another customer's card: 404, authorizations not fetched")
    void tpp_foreignCardTransactions_notFound() {
        loginTpp();
        consentWith("card_transactions_read");
        UUID cardId = UUID.randomUUID();
        when(accountRepository.findById(cardId)).thenReturn(Optional.empty());
        when(cardServiceClient.getCard(cardId)).thenReturn(Optional.of(new CardServiceClient.CardDto(
                cardId, "DEBIT", "ACTIVE", "411111", "1111", "2812", UUID.randomUUID(), null, "Debit")));

        assertThatThrownBy(() -> controller.getTransactions(cardId, null, null, 0, null, CONSENT))
                .hasFieldOrPropertyWithValue("errorCode", "ACCOUNT_NOT_FOUND");
        verify(cardServiceClient, never()).getCardAuthorizations(any());
    }

    @Test
    @DisplayName("transactions links: a page past the end (even Integer.MAX_VALUE) gets no Next and a Prev to the last page")
    void transactionLinks_pageBeyondEnd_noOverflow() {
        UUID id = UUID.randomUUID();
        @SuppressWarnings("unchecked")
        Map<String, Object> links = (Map<String, Object>) AccountInfoController
                .wrapTransactions(id, List.of(), 3, Integer.MAX_VALUE, null, null).get("Links");

        assertThat(links).doesNotContainKey("Next");
        assertThat(links.get("Prev")).isEqualTo("/open-banking/v3.1/aisp/accounts/" + id + "/transactions?page=2");
        assertThat(links.get("Last")).isEqualTo("/open-banking/v3.1/aisp/accounts/" + id + "/transactions?page=2");

        @SuppressWarnings("unchecked")
        Map<String, Object> middle = (Map<String, Object>) AccountInfoController
                .wrapTransactions(id, List.of(), 3, 1, null, null).get("Links");
        assertThat(middle.get("Next")).isEqualTo("/open-banking/v3.1/aisp/accounts/" + id + "/transactions?page=2");
        assertThat(middle.get("Prev")).isEqualTo("/open-banking/v3.1/aisp/accounts/" + id + "/transactions?page=0");
    }

    // ── C.3: Open Banking reports cards (and bank balances) in their own currency, in major units ──

    private UUID ownCard(String type) {
        UUID cardId = UUID.randomUUID();
        when(accountRepository.findById(cardId)).thenReturn(Optional.empty());
        when(cardServiceClient.getCard(cardId)).thenReturn(Optional.of(new CardServiceClient.CardDto(
                cardId, type, "ACTIVE", "411111", "1111", "2812", CUSTOMER_ID, null, "Card")));
        return cardId;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> body, String list) {
        Map<String, Object> data = (Map<String, Object>) body.get("Data");
        return (List<Map<String, Object>>) data.get(list);
    }

    private static Map<String, Object> first(Map<String, Object> body, String list) {
        return list(body, list).get(0);
    }

    private Map<String, Object> cardBalance(String type, String available, String currency) {
        loginTpp();
        consentWith("card_balances_read");
        UUID cardId = ownCard(type);
        when(cardServiceClient.getCardBalance(cardId)).thenReturn(Optional.of(new CardServiceClient.CardBalanceDto(
                available == null ? null : new BigDecimal(available), type, currency)));
        return first(controller.getBalances(cardId, null, CONSENT).getBody(), "Balance");
    }

    @Test
    @DisplayName("C.3 card balance: the card's own currency and figure (it was always \"840\")")
    void cardBalance_ownCurrency() {
        Map<String, Object> balance = cardBalance("PREPAID", "120.5000", "NGN");

        assertThat(balance.get("Amount")).isEqualTo(Map.of("Amount", "120.50", "Currency", "NGN"));
        assertThat(balance.get("Type")).isEqualTo("InterimAvailable");
    }

    @Test
    @DisplayName("C.3 card balance: a credit card with no credit line is CreditLine 0 in its currency")
    void cardBalance_creditNoLine_zero() {
        Map<String, Object> balance = cardBalance("CREDIT", null, "USD");

        assertThat(balance.get("Amount")).isEqualTo(Map.of("Amount", "0.00", "Currency", "USD"));
        assertThat(balance.get("Type")).isEqualTo("CreditLine");
    }

    @Test
    @DisplayName("C.3 card balance: a debit card whose figure can't be read is 503, never a made-up 0.00")
    void cardBalance_noFigure_unavailable() {
        assertThatThrownBy(() -> cardBalance("DEBIT", null, null))
                .hasFieldOrPropertyWithValue("errorCode", "CARD_BALANCE_UNAVAILABLE")
                .hasFieldOrPropertyWithValue("httpStatus", org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    @DisplayName("C.3 card balance: card-service unreachable is 503")
    void cardBalance_cardServiceDown_unavailable() {
        loginTpp();
        consentWith("card_balances_read");
        UUID cardId = ownCard("PREPAID");
        when(cardServiceClient.getCardBalance(cardId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> controller.getBalances(cardId, null, CONSENT))
                .hasFieldOrPropertyWithValue("errorCode", "CARD_BALANCE_UNAVAILABLE");
    }

    private List<Map<String, Object>> cardTransactions(CardServiceClient.CardAuthDto... auths) {
        loginTpp();
        consentWith("card_transactions_read");
        UUID cardId = ownCard("DEBIT");
        when(cardServiceClient.getCardAuthorizations(cardId)).thenReturn(List.of(auths));
        return list(controller.getTransactions(cardId, null, null, 0, null, CONSENT).getBody(), "Transaction");
    }

    private static CardServiceClient.CardAuthDto auth(String amountMinor, String de49) {
        return new CardServiceClient.CardAuthDto(UUID.randomUUID(), "000123", "R1", new BigDecimal(amountMinor), de49,
                "00", "Shop", "M1", "5411", true, java.time.Instant.parse("2026-12-19T10:00:00Z"));
    }

    @Test
    @DisplayName("C.3 card transaction: DE4 minor units → major units, DE49 numeric → alphabetic (was \"2500.0000\" / \"566\")")
    void cardTransaction_majorUnitsAlphabetic() {
        Map<String, Object> tx = cardTransactions(auth("2500.0000", "566")).get(0);

        assertThat(tx.get("Amount")).isEqualTo(Map.of("Amount", "25.00", "Currency", "NGN"));
        assertThat(tx).doesNotContainKey("CurrencyExchange");
    }

    @Test
    @DisplayName("C.3 card transaction: each currency's own decimals — JPY 0, KWD 3")
    void cardTransaction_currencyDecimals() {
        List<Map<String, Object>> txs = cardTransactions(auth("2500", "392"), auth("12345", "414"));

        assertThat(txs.get(0).get("Amount")).isEqualTo(Map.of("Amount", "2500", "Currency", "JPY"));
        assertThat(txs.get(1).get("Amount")).isEqualTo(Map.of("Amount", "12.345", "Currency", "KWD"));
    }

    @Test
    @DisplayName("C.3 card transaction: billed in another currency — Amount is what the card paid, CurrencyExchange the merchant's")
    void cardTransaction_billedInCardCurrency_currencyExchange() {
        CardServiceClient.CardAuthDto usdAtNgnCard = new CardServiceClient.CardAuthDto(UUID.randomUUID(), "000124",
                "R2", new BigDecimal("1000"), "840", "00", "Shop", "M1", "5411", true,
                java.time.Instant.parse("2026-12-19T10:00:00Z"), new BigDecimal("1550000"), "566", "31550000");

        Map<String, Object> tx = cardTransactions(usdAtNgnCard).get(0);

        assertThat(tx.get("Amount")).isEqualTo(Map.of("Amount", "15500.00", "Currency", "NGN"));
        assertThat(tx.get("CurrencyExchange")).isEqualTo(Map.of(
                "SourceCurrency", "USD", "TargetCurrency", "NGN", "UnitCurrency", "USD",
                "ExchangeRate", "1550",
                "InstructedAmount", Map.of("Amount", "10.00", "Currency", "USD")));
    }

    @Test
    @DisplayName("C.3 card transaction: a currency that isn't ISO 4217 is left out, never shown in a guessed one")
    void cardTransaction_unreadableCurrency_leftOut() {
        List<Map<String, Object>> txs = cardTransactions(auth("100", "ABC"), auth("100", null), auth("2500", "566"));

        assertThat(txs).singleElement()
                .satisfies(tx -> assertThat(tx.get("Amount")).isEqualTo(Map.of("Amount", "25.00", "Currency", "NGN")));
    }

    @Test
    @DisplayName("C.3 accounts list: a card carries its Currency — debit from its linked account, prepaid from card-service")
    void cardAccount_currency() {
        loginTpp();
        consentWith("card_read");
        UUID linked = UUID.randomUUID();
        Account linkedAccount = account(CUSTOMER_ID);
        linkedAccount.setCurrencyCode("KES");
        when(accountRepository.findById(linked)).thenReturn(Optional.of(linkedAccount));
        UUID prepaid = UUID.randomUUID();
        UUID unknown = UUID.randomUUID();
        when(cardServiceClient.getCardsForCustomer(CUSTOMER_ID)).thenReturn(List.of(
                new CardServiceClient.CardDto(UUID.randomUUID(), "DEBIT", "ACTIVE", "411111", "1111", "2812",
                        CUSTOMER_ID, linked, "Debit"),
                new CardServiceClient.CardDto(prepaid, "PREPAID", "ACTIVE", "411111", "2222", "2812",
                        CUSTOMER_ID, null, "Prepaid"),
                new CardServiceClient.CardDto(unknown, "PREPAID", "ACTIVE", "411111", "3333", "2812",
                        CUSTOMER_ID, null, "Prepaid")));
        when(cardServiceClient.getCardBalance(prepaid)).thenReturn(Optional.of(
                new CardServiceClient.CardBalanceDto(BigDecimal.TEN, "PREPAID", "NGN")));
        when(cardServiceClient.getCardBalance(unknown)).thenReturn(Optional.empty());

        List<Map<String, Object>> cards = list(controller.getAccounts(null, CONSENT).getBody(), "Account");

        assertThat(cards.get(0).get("Currency")).isEqualTo("KES");
        assertThat(cards.get(1).get("Currency")).isEqualTo("NGN");
        assertThat(cards.get(2)).as("unreadable: left out, not guessed").doesNotContainKey("Currency");
    }

    @Test
    @DisplayName("C.3 bank balance: booked and available, unsigned with Debit when overdrawn (was one signed ClosingAvailable)")
    void bankBalance_bookedAndAvailable_overdrawn() {
        loginTpp();
        consentWith("balances_read");
        UUID accountId = UUID.randomUUID();
        Account overdrawn = account(CUSTOMER_ID);
        overdrawn.setBalance(new BigDecimal("-500.0000"));
        overdrawn.setCurrencyCode("NGN");
        when(accountRepository.findById(accountId)).thenReturn(Optional.of(overdrawn));
        when(accountService.cardFunds(accountId)).thenReturn(funds(accountId, "250.1234"));

        List<Map<String, Object>> balances = list(controller.getBalances(accountId, null, CONSENT).getBody(), "Balance");

        assertThat(balances).extracting(b -> b.get("Type")).containsExactly("InterimBooked", "InterimAvailable");
        assertThat(balances.get(0).get("Amount")).isEqualTo(Map.of("Amount", "500.00", "Currency", "NGN"));
        assertThat(balances.get(0).get("CreditDebitIndicator")).isEqualTo("Debit");
        assertThat(balances.get(1).get("Amount")).as("4-decimal ledger figures shown exactly, not rounded")
                .isEqualTo(Map.of("Amount", "250.1234", "Currency", "NGN"));
        assertThat(balances.get(1).get("CreditDebitIndicator")).isEqualTo("Credit");
    }
}
