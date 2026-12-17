package com.cba.card.card;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Luhn — the ISO/IEC 7812-1 check digit")
class LuhnTest {

    @Test
    @DisplayName("published test numbers pass; one changed digit fails")
    void validates() {
        assertThat(Luhn.isValid("79927398713")).isTrue();          // the textbook example
        assertThat(Luhn.isValid("4111111111111111")).isTrue();     // Visa test card
        assertThat(Luhn.isValid("4111111111111112")).isFalse();
        assertThat(Luhn.isValid("41111111111111a1")).isFalse();
        assertThat(Luhn.isValid(null)).isFalse();
    }

    @Test
    @DisplayName("checkDigit gives the digit that completes the number")
    void checkDigit() {
        assertThat(Luhn.checkDigit("7992739871")).isEqualTo(3);
        assertThat(Luhn.checkDigit("411111111111111")).isEqualTo(1);
    }

    @Test
    @DisplayName("cardNumber pads the account, appends the check digit, refuses an account that doesn't fit")
    void cardNumber() {
        String pan = Luhn.cardNumber("45000000", 42, 16);
        assertThat(pan).isEqualTo("450000000000042" + Luhn.checkDigit("450000000000042"));
        assertThat(Luhn.isValid(pan)).isTrue();
        assertThat(Luhn.cardNumber("450000", 1, 16)).hasSize(16).startsWith("450000000000001");
        assertThatThrownBy(() -> Luhn.cardNumber("45000000", 10_000_000, 16))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("completeAt makes any position the check: a valid number for every index, last digits kept")
    void completeAtEveryIndex() {
        Random random = new Random(7);
        for (int run = 0; run < 200; run++) {
            StringBuilder digits = new StringBuilder();
            for (int i = 0; i < 16; i++) digits.append(random.nextInt(10));
            int index = random.nextInt(16);
            String done = Luhn.completeAt(digits.toString(), index);
            assertThat(Luhn.isValid(done)).isTrue();
            for (int i = 0; i < 16; i++) {
                if (i != index) assertThat(done.charAt(i)).isEqualTo(digits.charAt(i));
            }
        }
    }
}
