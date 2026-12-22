package com.cba.notification;

import com.cba.common.exception.CbaException;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fills a notification template's {@code {{placeholders}}} (deposit open items N2a).
 *
 * <p>Only the names in {@link #PLACEHOLDERS} exist. A template that names any other is refused when it is saved
 * ({@code 400 UNKNOWN_PLACEHOLDER}) — a typo would otherwise reach a customer as a literal {@code {{custmerName}}}.
 * Rendering a placeholder the caller has no value for fails rather than sending a gap: the send is logged FAILED.
 * Messages are plain text (email and SMS), so values are inserted as they are.
 */
public final class TemplateRenderer {

    /** Every placeholder a template may use. */
    public static final Set<String> PLACEHOLDERS = Set.of(
            "customerName", "accountNumber", "accountType", "amount", "currency",
            "loanNumber", "dueDate", "instalmentNumber");

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([A-Za-z0-9_]+)\\s*}}");

    private TemplateRenderer() { }

    /** {@code 400 UNKNOWN_PLACEHOLDER} when the subject or body names a placeholder that doesn't exist. */
    public static void requireKnown(String subject, String body) {
        Set<String> unknown = new LinkedHashSet<>();
        for (String text : new String[] { subject, body }) {
            if (text == null) continue;
            Matcher m = PLACEHOLDER.matcher(text);
            while (m.find()) {
                if (!PLACEHOLDERS.contains(m.group(1))) unknown.add(m.group(1));
            }
        }
        if (!unknown.isEmpty()) {
            throw CbaException.badRequest("UNKNOWN_PLACEHOLDER",
                    "Unknown placeholder " + String.join(", ", unknown.stream().map(n -> "{{" + n + "}}").toList())
                            + ". Placeholders: " + String.join(", ", PLACEHOLDERS.stream().sorted()
                            .map(n -> "{{" + n + "}}").toList()));
        }
    }

    /** The text with every placeholder replaced; {@link IllegalArgumentException} when a value is missing. */
    public static String render(String text, Map<String, String> values) {
        if (text == null) return null;
        Matcher m = PLACEHOLDER.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String value = values.get(m.group(1));
            if (value == null) {
                throw new IllegalArgumentException("No value for {{" + m.group(1) + "}}");
            }
            m.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        m.appendTail(out);
        return out.toString();
    }
}
