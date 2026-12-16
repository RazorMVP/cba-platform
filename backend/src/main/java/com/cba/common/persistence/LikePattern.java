package com.cba.common.persistence;

import java.util.Locale;

/**
 * LIKE patterns built from what a user typed. {@code \}, {@code %} and {@code _} are escaped so they
 * match themselves; use with {@code ESCAPE '\'} in SQL and JPQL. Without it a search for {@code %}
 * matched every row.
 */
public final class LikePattern {

    private LikePattern() {
    }

    /** The text escaped for a LIKE pattern. */
    public static String escape(String text) {
        return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /** {@code %text%}, lower-cased and escaped: "contains", for {@code lower(column) LIKE ? ESCAPE '\'}. */
    public static String containsLower(String text) {
        return "%" + escape(text.strip().toLowerCase(Locale.ROOT)) + "%";
    }
}
