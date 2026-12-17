package com.cba.card.auth;

import com.cba.card.card.CardService;
import com.cba.card.integration.AbstractCardIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A reversal finds its original by DE90 (STAN + DE7), else by STAN at its terminal within the
 * authorization lifetime — not by card + STAN alone (2.1 PR B, decision D3a). STANs are six digits,
 * kept per terminal and wrapping, so card + STAN named another terminal's or another day's transaction:
 * the reversal was refused as "already reversed", or reversed the wrong one. The originals here are
 * declines (a reversal of a decline gives nothing back and only records the 0400), so the tests see the
 * matching alone; {@code reversal_of} says which original each 0400 reversed.
 */
@DisplayName("Card reversals — matched by DE90 and terminal, not card + STAN alone")
class ReversalMatchingIntegrationTest extends AbstractCardIntegrationTest {

    static final UUID PREPAID_PRODUCT = UUID.fromString("11111111-0001-0001-0001-000000000003");
    static final BigDecimal AMOUNT = new BigDecimal("1000");

    @Autowired CardService cardService;
    @Autowired CardAuthorizationService authorizations;
    @Autowired JdbcTemplate jdbc;

    private static String pan() {
        return "4300" + String.format("%012d", ThreadLocalRandom.current().nextLong(1_000_000_000_000L));
    }

    private UUID card(String pan) {
        return cardService.issueCard(PREPAID_PRODUCT, UUID.randomUUID(), null, true, pan, "2912", "USD").getId();
    }

    /** An authorization the issuer declined, {@code hoursAgo} hours ago. */
    private UUID original(UUID cardId, String stan, String terminal, String de7, int hoursAgo) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO authorization_log (id, card_id, stan, mti, response_code, amount, currency_code,
                                               terminal_id, transmission_datetime, created_at)
                VALUES (?, ?, ?, '0100', '05', ?, '840', ?, ?, now() - make_interval(hours => ?))""",
                id, cardId, stan, AMOUNT, terminal, de7, hoursAgo);
        return id;
    }

    private static String de90(String stan, String de7) {
        return "0100" + stan + de7 + "00000000000" + "00000000000";
    }

    private List<UUID> reversalsOf(UUID cardId, String stan) {
        return jdbc.queryForList("""
                SELECT reversal_of FROM authorization_log
                WHERE card_id = ? AND stan = ? AND mti = '0400' ORDER BY created_at""", UUID.class, cardId, stan);
    }

    @Test
    @DisplayName("same STAN at two terminals, no DE90: each reversal reverses its own terminal's authorization")
    void sameStanTwoTerminals() {
        String pan = pan();
        UUID card = card(pan);
        UUID atA = original(card, "551001", "TERM000A", null, 2);
        UUID atB = original(card, "551001", "TERM000B", null, 1);   // newer — card + STAN alone picked this

        assertThat(authorizations.reverse(pan, AMOUNT, "551001", null, null, null, "TERM000A")).isEqualTo("00");
        assertThat(authorizations.reverse(pan, AMOUNT, "551001", null, null, null, "TERM000B")).isEqualTo("00");

        assertThat(reversalsOf(card, "551001")).containsExactly(atA, atB);
    }

    @Test
    @DisplayName("DE90 names the original's DE7: the exact one, even when a newer row shares STAN and terminal")
    void de90PicksExactOriginal() {
        String pan = pan();
        UUID card = card(pan);
        UUID older = original(card, "552001", "TERM000A", "1217101500", 3);
        original(card, "552001", "TERM000A", "1217111500", 1);

        assertThat(authorizations.reverse(pan, AMOUNT, "552901", de90("552001", "1217101500"), null, null, "TERM000A"))
                .isEqualTo("00");

        assertThat(reversalsOf(card, "552901")).containsExactly(older);
    }

    @Test
    @DisplayName("the same STAN a day later is a new transaction: its reversal is not refused as already done")
    void sameStanLaterIsNew() {
        String pan = pan();
        UUID card = card(pan);
        UUID lastWeek = original(card, "553001", "TERM000A", null, 24 * 8);   // outside the 7-day window
        assertThat(authorizations.reverse(pan, AMOUNT, "553001", null, null, null, null)).isEqualTo("25");
        // What the old code left behind for it: a 0400 with that STAN, before reversal_of existed.
        jdbc.update("""
                INSERT INTO authorization_log (id, card_id, stan, mti, response_code, amount, currency_code,
                                               terminal_id, created_at)
                VALUES (gen_random_uuid(), ?, '553001', '0400', '00', ?, '840', 'TERM000A', now() - interval '8 days')""",
                card, AMOUNT);
        UUID today = original(card, "553001", "TERM000A", null, 1);

        assertThat(authorizations.reverse(pan, AMOUNT, "553001", null, null, null, "TERM000A")).isEqualTo("00");

        assertThat(reversalsOf(card, "553001")).containsExactly(null, today).doesNotContain(lastWeek);
    }

    @Test
    @DisplayName("a repeated 0400 (same STAN, same original) is answered 00 and recorded once")
    void repeatIsIdempotent() {
        String pan = pan();
        UUID card = card(pan);
        UUID original = original(card, "554001", "TERM000A", "1217121500", 1);
        String de90 = de90("554001", "1217121500");

        assertThat(authorizations.reverse(pan, AMOUNT, "554901", de90, null, null, "TERM000A")).isEqualTo("00");
        assertThat(authorizations.reverse(pan, AMOUNT, "554901", de90, null, null, "TERM000A")).isEqualTo("00");

        assertThat(reversalsOf(card, "554901")).containsExactly(original);
    }

    @Test
    @DisplayName("DE90 names a DE7 no row has: not located (25) — a same-STAN row with another DE7 is another sale")
    void de90WithUnknownTransmissionIsNotLocated() {
        String pan = pan();
        UUID card = card(pan);
        original(card, "555001", "TERM000A", "1217131500", 1);

        assertThat(authorizations.reverse(pan, AMOUNT, "555901", de90("555001", "1217091500"), null, null, "TERM000A"))
                .isEqualTo("25");

        assertThat(reversalsOf(card, "555901")).isEmpty();
    }
}
