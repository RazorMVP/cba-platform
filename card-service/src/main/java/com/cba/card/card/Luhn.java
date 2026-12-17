package com.cba.card.card;

/**
 * The Luhn (mod 10) check of ISO/IEC 7812-1, which every card number carries in its last digit and
 * terminals and networks verify before a transaction leaves them (2.1, cont. 104: BaaS card numbers
 * were BIN + random digits with no check digit).
 */
public final class Luhn {

    private Luhn() {}

    /** True when {@code number} is all digits and passes the mod-10 check. */
    public static boolean isValid(String number) {
        if (number == null || number.length() < 2 || !number.chars().allMatch(Character::isDigit)) return false;
        return sum(number, false) % 10 == 0;
    }

    /** The digit to append to {@code payload} so the result passes the check. */
    public static int checkDigit(String payload) {
        if (payload == null || payload.isEmpty() || !payload.chars().allMatch(Character::isDigit)) {
            throw new IllegalArgumentException("payload must be digits");
        }
        return (10 - sum(payload, true) % 10) % 10;
    }

    /**
     * A card number of {@code length} digits: {@code prefix}, then {@code account} zero-padded to fill
     * the rest, then the check digit.
     *
     * @throws IllegalArgumentException when {@code account} doesn't fit
     */
    public static String cardNumber(String prefix, long account, int length) {
        int width = length - prefix.length() - 1;
        String digits = String.valueOf(account);
        if (account < 0 || width < 1 || digits.length() > width) {
            throw new IllegalArgumentException("account number " + account + " doesn't fit " + width + " digits");
        }
        String payload = prefix + "0".repeat(width - digits.length()) + digits;
        return payload + checkDigit(payload);
    }

    /**
     * A card number of {@code length} digits: {@code prefix}, random account digits drawn from {@code random}
     * (a {@link java.security.SecureRandom} outside tests), then the check digit. Random, not sequential: a
     * sequential number tells whoever holds one card the numbers of the cards issued next to it — the
     * enumeration step of a BIN attack.
     */
    public static String randomCardNumber(String prefix, int length, java.util.random.RandomGenerator random) {
        int width = length - prefix.length() - 1;
        if (width < 1 || width > 18) throw new IllegalArgumentException("no room for account digits");
        long bound = 1;
        for (int i = 0; i < width; i++) bound *= 10;
        return cardNumber(prefix, random.nextLong(bound), length);
    }

    /**
     * {@code digits} with the digit at {@code index} replaced so the whole number passes the check —
     * for numbers whose last digits are fixed (a DPAN keeps its card's last four). One digit always
     * fits: doubling, with 9 taken off above 9, maps 0–9 onto 0–9.
     */
    public static String completeAt(String digits, int index) {
        char[] chars = digits.toCharArray();
        for (char d = '0'; d <= '9'; d++) {
            chars[index] = d;
            String candidate = new String(chars);
            if (isValid(candidate)) return candidate;
        }
        throw new IllegalArgumentException("no digit at " + index + " completes " + digits.length() + " digits");
    }

    /**
     * Sum of the digits, every second one doubled (minus 9 when over 9), counting from the right.
     * {@code payloadOnly}: the check digit is still to be appended, so doubling starts at the last digit.
     */
    private static int sum(String number, boolean payloadOnly) {
        int sum = 0;
        boolean doubled = payloadOnly;
        for (int i = number.length() - 1; i >= 0; i--) {
            int d = number.charAt(i) - '0';
            if (doubled) {
                d *= 2;
                if (d > 9) d -= 9;
            }
            sum += d;
            doubled = !doubled;
        }
        return sum;
    }
}
