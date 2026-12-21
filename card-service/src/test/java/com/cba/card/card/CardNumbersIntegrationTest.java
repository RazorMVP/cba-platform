package com.cba.card.card;

import com.cba.card.integration.AbstractCardIntegrationTest;
import com.cba.card.token.TokenService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * BaaS card numbers and DPANs carry a Luhn check digit and are redrawn on a clash (2.1, cont. 104).
 * They had no check digit — refused by any terminal that checks Luhn — and a repeat on UNIQUE pan_hash
 * was a 500. The account digits stay random (SecureRandom): sequential numbers could be enumerated.
 */
@DisplayName("Card numbers — BIN + random digits + Luhn, never repeated, also under concurrency")
class CardNumbersIntegrationTest extends AbstractCardIntegrationTest {

    @Autowired CardService cardService;
    @Autowired CardSecrets cardSecrets;
    @Autowired TokenService tokenService;
    @Autowired JdbcTemplate jdbc;

    private UUID product() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO card_products (id, name, card_type, bin_range_start, bin_range_end) "
                + "VALUES (?, ?, 'PREPAID', '43000000', '43999999')", id, "Card numbers IT " + id);
        return id;
    }

    @Test
    @DisplayName("300 BaaS cards from 6 threads: all distinct, all under the BIN, all Luhn-valid; their DPANs too")
    void cardsAndTokens() throws Exception {
        UUID product = product();
        List<Callable<Card>> issue = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            issue.add(() -> cardService.issueCard(product, UUID.randomUUID(), null, true, "NGN"));
        }
        ExecutorService pool = Executors.newFixedThreadPool(6);
        List<Card> cards = new ArrayList<>();
        try {
            for (Future<Card> f : pool.invokeAll(issue)) cards.add(f.get());
        } finally {
            pool.shutdownNow();
        }

        Set<String> hashes = new HashSet<>();
        for (Card card : cards) {
            String pan = cardSecrets.decrypt(card.getPanEncrypted());
            assertThat(pan).hasSize(16).startsWith("43000000");
            assertThat(Luhn.isValid(pan)).as("Luhn check of a card under BIN 430000").isTrue();
            hashes.add(card.getPanHash());
        }
        assertThat(hashes).hasSize(300);

        Set<String> dpans = new HashSet<>();
        for (Card card : cards.subList(0, 50)) {
            String dpan = tokenService.tokenize(card.getId(), card.getCustomerId()).dpan();
            assertThat(dpan).hasSize(16).endsWith(card.getPanSuffix());
            assertThat(Luhn.isValid(dpan)).isTrue();
            dpans.add(dpan);
        }
        assertThat(dpans).hasSize(50);
    }
}
