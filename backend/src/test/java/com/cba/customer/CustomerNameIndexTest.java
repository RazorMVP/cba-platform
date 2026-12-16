package com.cba.customer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("CustomerNameIndex — blind index for customer names")
class CustomerNameIndexTest {

    static final String KEY = "unit-test-name-index-key-0123456789abcdef";
    final CustomerNameIndex index = new CustomerNameIndex(KEY, false);

    private boolean finds(String[] stored, String query) {
        Set<String> row = Set.of(stored);
        String[] wanted = index.queryTokens(query);
        return wanted.length > 0 && Arrays.stream(wanted).allMatch(row::contains);
    }

    // ── normalisation ────────────────────────────────────────────────────────

    @Test
    @DisplayName("words: tone marks and accents removed, lower case, apostrophes dropped, split on hyphens and spaces, no duplicates")
    void words() {
        assertThat(CustomerNameIndex.words("Adébáyọ̀  O'Neil-Ogunleye Li adebayo"))
                .containsExactly("adebayo", "oneil", "ogunleye", "li");
        assertThat(CustomerNameIndex.words("Ngozi’s  Okafor2")).containsExactly("ngozis", "okafor2");
        assertThat(CustomerNameIndex.words("  -- %_ ")).isEmpty();
        assertThat(CustomerNameIndex.words(null)).isEmpty();
    }

    // ── what is stored ───────────────────────────────────────────────────────

    @Test
    @DisplayName("every row has exactly 64 entries, so its size says nothing about the name")
    void fixedSize() {
        assertThat(index.tokens("Li", "Wu")).hasSize(CustomerNameIndex.ENTRIES);
        assertThat(index.tokens("Oluwaseyifunmi", "Adebayo-Ogunleye")).hasSize(CustomerNameIndex.ENTRIES);
        assertThat(index.tokens(null, null)).hasSize(CustomerNameIndex.ENTRIES);
    }

    @Test
    @DisplayName("a name with more tokens than 64 keeps them all")
    void longNameKeepsEverything() {
        String many = "Abcdefghijkl Bcdefghijklm Cdefghijklmn Defghijklmno Efghijklmnop Fghijklmnopq Ghijklmnopqr";
        String[] row = index.tokens(many, "Hijklmnopqrs");
        assertThat(row.length).isGreaterThan(CustomerNameIndex.ENTRIES);
        assertThat(finds(row, "hijklmnopqrs ghi")).isTrue();
    }

    @Test
    @DisplayName("every stored entry is an opaque 22-character value, never the name")
    void nothingReadable() {
        String[] row = index.tokens("Adebayo", "Ogunleye");
        assertThat(row).allSatisfy(t -> {
            assertThat(t).hasSize(22).matches("[A-Za-z0-9_-]+");
            assertThat(t.toLowerCase()).doesNotContain("adebayo", "ogunleye");
        });
    }

    @Test
    @DisplayName("the same name twice: different rows (random padding and order), the same real tokens")
    void paddingIsRandom() {
        String[] a = index.tokens("Adebayo", "Okafor");
        String[] b = index.tokens("Adebayo", "Okafor");
        assertThat(a).isNotEqualTo(b);
        assertThat(finds(a, "adebayo okafor")).isTrue();
        assertThat(finds(b, "adebayo okafor")).isTrue();
    }

    // ── what a search finds ──────────────────────────────────────────────────

    @Test
    @DisplayName("whole names, 3+-letter prefixes, any case, accent-free spelling, every word must match")
    void searchMatches() {
        String[] row = index.tokens("Adébáyọ̀", "Ogunleye");
        assertThat(finds(row, "Adebayo")).isTrue();
        assertThat(finds(row, "ade")).isTrue();
        assertThat(finds(row, "ADÉBÁ")).isTrue();
        assertThat(finds(row, "ogun ade")).isTrue();
        assertThat(finds(row, "adebayo okafor")).isFalse();   // every word must match
        assertThat(finds(row, "adebayx")).isFalse();
        assertThat(finds(row, "bayo")).isFalse();             // prefixes, not substrings
    }

    @Test
    @DisplayName("a word under 3 letters must be a whole name word")
    void shortWords() {
        assertThat(finds(index.tokens("Li", "Wei"), "li")).isTrue();
        assertThat(finds(index.tokens("Li", "Wei"), "li wei")).isTrue();
        assertThat(finds(index.tokens("Adebayo", "Okafor"), "ad")).isFalse();
    }

    @Test
    @DisplayName("prefixes stop at 12 letters: a longer typed word matches on its first 12")
    void prefixCap() {
        String[] row = index.tokens("Oluwaseyifunmi", "Bello");
        assertThat(finds(row, "oluwaseyifunmi")).isTrue();
        assertThat(finds(row, "oluwaseyifu")).isTrue();
        assertThat(finds(row, "oluwaseyifunXY")).isTrue();
    }

    @Test
    @DisplayName("text with no letters or digits gives no query tokens")
    void emptyQuery() {
        assertThat(index.queryTokens("%_ -")).isEmpty();
        assertThat(index.queryTokens("")).isEmpty();
    }

    @Test
    @DisplayName("a serialised Customer (responses, audit values) never carries the index or the names it was built from")
    void neverSerialised() throws Exception {
        Customer c = new Customer();
        c.setFirstName("Adebayo");
        c.setLastName("Okafor");
        c.setNameIndex(index.tokens("Adebayo", "Okafor"));
        c.setIndexedNames("Adebayo Okafor");
        String json = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().writeValueAsString(c);
        assertThat(json).doesNotContain("nameIndex", "indexedNames", c.getNameIndex()[0]);
    }

    // ── the key ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("another key gives no token in common, and another key check value")
    void keySeparation() {
        CustomerNameIndex other = new CustomerNameIndex("another-name-index-key-0123456789abcdef", false);
        Set<String> mine = Set.of(index.tokens("Adebayo", "Okafor"));
        List<String> theirs = Arrays.stream(other.queryTokens("adebayo okafor ade oka")).toList();
        assertThat(theirs).noneMatch(mine::contains);
        assertThat(other.keyCheckValue()).isNotEqualTo(index.keyCheckValue());
        assertThat(new CustomerNameIndex(KEY, false).keyCheckValue()).isEqualTo(index.keyCheckValue());
    }

    @Test
    @DisplayName("startup: a missing key is refused outside dev mode; dev mode uses the public dev key")
    void missingKey() {
        assertThatThrownBy(() -> new CustomerNameIndex("", false))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("CUSTOMER_NAME_INDEX_KEY");
        assertThat(CustomerNameIndex.checkKey(null, true)).isEqualTo(CustomerNameIndex.DEV_KEY);
    }

    @Test
    @DisplayName("startup: every publicly known value is refused outside dev mode")
    void publicKeys() {
        Set<String> refused = CustomerNameIndex.KNOWN_PUBLIC_KEYS.stream().filter(k -> {
            try {
                CustomerNameIndex.checkKey(k, false);
                return false;
            } catch (IllegalStateException e) {
                return true;
            }
        }).collect(Collectors.toSet());
        assertThat(refused).isEqualTo(CustomerNameIndex.KNOWN_PUBLIC_KEYS);
    }

    @Test
    @DisplayName("startup: a key under 32 bytes is refused, even in dev mode")
    void shortKey() {
        assertThatThrownBy(() -> CustomerNameIndex.checkKey("k".repeat(31), false)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> CustomerNameIndex.checkKey("k".repeat(31), true)).isInstanceOf(IllegalStateException.class);
        assertThat(CustomerNameIndex.checkKey("k".repeat(32), false)).hasSize(32);
    }
}
