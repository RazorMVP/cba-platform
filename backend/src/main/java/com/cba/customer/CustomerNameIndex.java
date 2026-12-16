package com.cba.customer;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Blind index for customer names. Names are stored encrypted with a random salt and IV
 * ({@link com.cba.common.crypto.FieldEncryptor}), so SQL can't compare them; this class turns a
 * name into keyed hashes (HMAC-SHA256) that SQL can compare, without the database ever holding
 * a readable name.
 *
 * <p>Each name word gives a whole-word token ({@code w:adebayo}) and a token per prefix of
 * {@value #MIN_PREFIX}–{@value #MAX_PREFIX} letters ({@code p:ade} … {@code p:adebayo}), so a
 * search can type part of a name. Every row is padded with random values to {@value #ENTRIES}
 * entries in random order, so a database copy doesn't show how long a name is.
 *
 * <p>The key ({@code cba.encryption.name-index-key}, env {@code CUSTOMER_NAME_INDEX_KEY}) is
 * separate from {@code ENCRYPTION_KEY}: with the key, anyone can test a guessed name against the
 * index, so it is as sensitive as the encryption key; without it a database copy shows only which
 * customers share a token. Changing it rebuilds the index ({@link CustomerNameIndexRebuilder}).
 */
@Component
public final class CustomerNameIndex {

    /** Entries per row: real tokens plus random padding. More real tokens than this are all kept. */
    static final int ENTRIES = 64;
    static final int MIN_PREFIX = 3;
    static final int MAX_PREFIX = 12;
    static final int MIN_KEY_BYTES = 32;
    /** Public, for local runs only — accepted only with {@code cba.encryption.allow-dev-name-index-key}. */
    static final String DEV_KEY = "cba-dev-customer-name-index-key-not-secret";
    /** Placeholders and dev defaults published in this repository (k8s secret, application.yml, compose). */
    static final Set<String> KNOWN_PUBLIC_KEYS = Set.of(DEV_KEY, "<CHANGE_ME>", "<CHANGE_ME_MIN_32_CHARS>",
            "changeme-32-char-secret-key!!!!", "test-encryption-key-32-chars!!!!",
            "dev_encryption_key_at_least_32_chars", "dev-encryption-key-change-in-prod");

    private static final String DOMAIN = "cba-name-v1|";
    private static final String CHECK_INPUT = "cba-name-index-check";
    private static final int HASH_BYTES = 16;
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public CustomerNameIndex(@Value("${cba.encryption.name-index-key:}") String key,
                             @Value("${cba.encryption.allow-dev-name-index-key:false}") boolean allowDevKey) {
        this.key = new SecretKeySpec(checkKey(key, allowDevKey).getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    /** Refuses a missing, short or public key unless dev mode allows the public dev key. */
    static String checkKey(String key, boolean allowDevKey) {
        if (key == null || key.isBlank()) {
            if (allowDevKey) {
                return DEV_KEY;
            }
            throw new IllegalStateException("backend: cba.encryption.name-index-key (CUSTOMER_NAME_INDEX_KEY) is not "
                    + "set. It keys the customer name search index; generate one with: openssl rand -base64 48");
        }
        if (KNOWN_PUBLIC_KEYS.contains(key) && !allowDevKey) {
            throw new IllegalStateException("backend: the customer name index key is a public default or "
                    + "placeholder. Set CUSTOMER_NAME_INDEX_KEY to a private value (openssl rand -base64 48).");
        }
        if (key.getBytes(StandardCharsets.UTF_8).length < MIN_KEY_BYTES) {
            throw new IllegalStateException("backend: the customer name index key is shorter than "
                    + MIN_KEY_BYTES + " bytes.");
        }
        return key;
    }

    /**
     * Words of a name, ready to hash: accents and tone marks removed (Adébáyọ̀ → adebayo), lower
     * case, apostrophes dropped (O'Neil → oneil), split on anything that isn't a letter or digit
     * (Adebayo-Ogunleye → adebayo, ogunleye), duplicates removed.
     */
    static List<String> words(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String plain = Normalizer.normalize(text, Normalizer.Form.NFKD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("['‘’ʼ`]", "");
        Set<String> out = new LinkedHashSet<>();
        for (String w : plain.split("[^\\p{L}\\p{N}]+")) {
            if (!w.isEmpty()) {
                out.add(w);
            }
        }
        return List.copyOf(out);
    }

    /** The index for a customer: {@value #ENTRIES} entries (or more, for very long names), random order. */
    public String[] tokens(String firstName, String lastName) {
        Set<String> real = new LinkedHashSet<>();
        for (String word : words(join(firstName, lastName))) {
            real.add(hash("w:" + word));
            int length = word.codePointCount(0, word.length());
            for (int n = MIN_PREFIX; n <= Math.min(length, MAX_PREFIX); n++) {
                real.add(hash("p:" + prefix(word, n)));
            }
        }
        List<String> all = new ArrayList<>(real);
        byte[] filler = new byte[HASH_BYTES];
        while (all.size() < ENTRIES) {
            random.nextBytes(filler);
            all.add(B64.encodeToString(filler));
        }
        Collections.shuffle(all, random);
        return all.toArray(String[]::new);
    }

    /**
     * What a search must find, one hash per typed word (all must match): a word under
     * {@value #MIN_PREFIX} letters must be a whole name word, a longer one matches as a prefix
     * (cut to {@value #MAX_PREFIX} letters, the longest prefix stored). Empty when the text has no
     * letters or digits.
     */
    public String[] queryTokens(String text) {
        return words(text).stream()
                .map(w -> {
                    int length = w.codePointCount(0, w.length());
                    return length < MIN_PREFIX ? hash("w:" + w) : hash("p:" + prefix(w, Math.min(length, MAX_PREFIX)));
                })
                .distinct()
                .toArray(String[]::new);
    }

    /** A value that changes when the key changes and reveals nothing about it (like a key check value). */
    public String keyCheckValue() {
        return hash(CHECK_INPUT);
    }

    private String hash(String token) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            byte[] full = mac.doFinal((DOMAIN + token).getBytes(StandardCharsets.UTF_8));
            return B64.encodeToString(Arrays.copyOf(full, HASH_BYTES));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    private static String prefix(String word, int codePoints) {
        return word.substring(0, word.offsetByCodePoints(0, codePoints));
    }

    private static String join(String first, String last) {
        return (first == null ? "" : first) + " " + (last == null ? "" : last);
    }
}
