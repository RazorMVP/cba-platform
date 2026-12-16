package com.cba.wallet;

import com.cba.account.Account;
import com.cba.account.AccountRepository;
import com.cba.common.exception.CbaException;
import com.cba.customer.Customer;
import com.cba.customer.CustomerRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * One currency per pocket: its total is a sum of balances, and amounts in different currencies
 * are never added without translation (IAS 21 §21).
 */
@ExtendWith(MockitoExtension.class)
class PocketServiceTest {

    @Mock PocketRepository pocketRepository;
    @Mock PocketAccountRepository pocketAccountRepository;
    @Mock AccountRepository accountRepository;
    @Mock CustomerRepository customerRepository;
    @InjectMocks PocketService service;

    private final UUID customerId = UUID.randomUUID();
    private final Customer customer = customer(customerId);

    private static Customer customer(UUID id) {
        Customer c = new Customer();
        c.setId(id);
        return c;
    }

    private Account account(String currency, String balance) {
        Account a = new Account();
        a.setId(UUID.randomUUID());
        a.setCustomer(customer);
        a.setCurrencyCode(currency);
        a.setBalance(new BigDecimal(balance));
        a.setAccountNumber("00" + Math.abs(a.getId().hashCode()));
        lenient().when(accountRepository.findById(a.getId())).thenReturn(Optional.of(a));
        return a;
    }

    private Pocket pocketWith(Account... accounts) {
        Pocket p = new Pocket();
        p.setId(UUID.randomUUID());
        p.setCustomerId(customerId);
        p.setName("Savings");
        p.setStatus(Pocket.PocketStatus.ACTIVE);
        for (Account a : accounts) {
            PocketAccount pa = new PocketAccount();
            pa.setPocket(p);
            pa.setAccount(a);
            p.getPocketAccounts().add(pa);
        }
        return p;
    }

    /** createPocket saves, links, then reads the pocket back by id. */
    private void savedPocketIsReadBack() {
        when(pocketRepository.save(any(Pocket.class))).thenAnswer(i -> {
            Pocket p = i.getArgument(0);
            p.setId(UUID.randomUUID());
            lenient().when(pocketRepository.findById(p.getId())).thenReturn(Optional.of(p));
            return p;
        });
    }

    @Test
    void createWithAccountsInOneCurrencyTotalsThemInThatCurrency() {
        Account a = account("NGN", "1000.5000");
        Account b = account("NGN", "250.0000");
        when(customerRepository.findById(customerId)).thenReturn(Optional.of(customer));
        savedPocketIsReadBack();

        PocketService.PocketResponse r = service.createPocket(new PocketService.CreatePocketRequest(
                customerId, "School fees", null, List.of(a.getId(), b.getId())));

        assertThat(r.currencyCode()).isEqualTo("NGN");
        assertThat(r.totalBalance()).isEqualByComparingTo("1250.5");
        assertThat(r.accounts()).hasSize(2);
    }

    @Test
    void createRefusesAccountsInTwoCurrencies() {
        Account ngn = account("NGN", "1000");
        Account usd = account("USD", "10");
        when(customerRepository.findById(customerId)).thenReturn(Optional.of(customer));
        savedPocketIsReadBack();

        assertThatThrownBy(() -> service.createPocket(new PocketService.CreatePocketRequest(
                customerId, "Mixed", null, List.of(ngn.getId(), usd.getId()))))
                .isInstanceOf(CbaException.class)
                .satisfies(e -> assertThat(((CbaException) e).getErrorCode()).isEqualTo("POCKET_CURRENCY_MISMATCH"))
                .hasMessageContaining("USD").hasMessageContaining("NGN");
    }

    @Test
    void linkRefusesAnAccountInAnotherCurrencyThanThePocketHolds() {
        Account ngn = account("NGN", "1000");
        Account usd = account("USD", "10");
        Pocket pocket = pocketWith(ngn);
        when(pocketRepository.findById(pocket.getId())).thenReturn(Optional.of(pocket));

        assertThatThrownBy(() -> service.linkAccounts(pocket.getId(), customerId, List.of(usd.getId())))
                .isInstanceOf(CbaException.class)
                .satisfies(e -> assertThat(((CbaException) e).getErrorCode()).isEqualTo("POCKET_CURRENCY_MISMATCH"));
        verify(pocketAccountRepository, never()).save(any());
    }

    @Test
    void aPocketAlreadyMixingCurrenciesHasNoTotalRatherThanAWrongOne() {
        Pocket legacy = pocketWith(account("NGN", "1000"), account("USD", "10"));

        PocketService.PocketResponse r = service.toResponse(legacy);

        assertThat(r.totalBalance()).isNull();
        assertThat(r.currencyCode()).isNull();
        assertThat(r.accounts()).extracting(PocketService.LinkedAccountSummary::currency).containsExactly("NGN", "USD");
    }

    @Test
    void anEmptyPocketTotalsZeroWithNoCurrency() {
        PocketService.PocketResponse r = service.toResponse(pocketWith());

        assertThat(r.totalBalance()).isEqualByComparingTo("0");
        assertThat(r.currencyCode()).isNull();
    }
}
