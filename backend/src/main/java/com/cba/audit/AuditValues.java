package com.cba.audit;

import com.fasterxml.jackson.annotation.JsonValue;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The values an audit entry records: field name → scalar, in insertion order, stored as a plain
 * JSON object in {@code audit_log.old_values} / {@code new_values}.
 *
 * <p>Only facts go in — ids, codes, statuses, amounts, dates, names of things the bank configures.
 * Never an entity, DTO or other object: {@code audit_log} is append-only and kept ten years, so
 * anything an object drags in (a nested customer with decrypted names, a webhook secret, a note)
 * could never be removed. A value that isn't a scalar, a nested {@code AuditValues} or a list of
 * those is refused here, naming the field. For personal data record which fields were set or
 * changed ({@code "changed": ["name", "accountNumber"]}), not the values.
 *
 * <p>Serialises exactly like the equivalent {@code Map.of(...)}: enums are written by name, UUIDs
 * and dates as ISO text (Spring Boot's default Jackson settings).
 */
public final class AuditValues {

    private final Map<String, Object> values;
    /** Set instead of {@link #values} by {@link #text}: the entry is a plain JSON string. */
    private final String text;

    private AuditValues(Map<String, Object> values, String text) {
        this.values = values == null ? null : Collections.unmodifiableMap(values);
        this.text = text;
    }

    /**
     * A plain text value (written as a JSON string, like the text overload of
     * {@code AuditLogService.log}) — for an entry whose old value is a status name and whose new
     * value has fields. Null stays null.
     */
    public static AuditValues text(String text) {
        return text == null ? null : new AuditValues(null, text);
    }

    /** {@code of("status", "ACTIVE", "amount", amount, …)} — keys are strings, values scalars. */
    public static AuditValues of(Object... keysAndValues) {
        if (keysAndValues.length % 2 != 0) {
            throw new IllegalArgumentException("AuditValues.of needs key/value pairs");
        }
        Builder builder = builder();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            if (!(keysAndValues[i] instanceof String key)) {
                throw new IllegalArgumentException("AuditValues.of: key " + (i / 2) + " is not a string");
            }
            builder.put(key, keysAndValues[i + 1]);
        }
        return builder.build();
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * The names of the fields whose value differs, from triples {@code (name, before, after)} —
     * for personal data and secrets, whose values are compared here and never recorded. On a
     * create pass {@code null} as before: the result lists the fields that were set.
     */
    public static List<String> changedFields(Object... nameBeforeAfter) {
        if (nameBeforeAfter.length % 3 != 0) {
            throw new IllegalArgumentException("changedFields needs (name, before, after) triples");
        }
        List<String> changed = new ArrayList<>();
        for (int i = 0; i < nameBeforeAfter.length; i += 3) {
            if (!Objects.equals(nameBeforeAfter[i + 1], nameBeforeAfter[i + 2])) {
                changed.add((String) nameBeforeAfter[i]);
            }
        }
        return changed;
    }

    /** The recorded value of a field (normalised: enums and UUIDs as text, collections as lists). */
    public Object get(String field) {
        return values == null ? null : values.get(field);
    }

    /** What is stored: the fields as a JSON object, or the {@link #text} as a JSON string. */
    @JsonValue
    public Object json() {
        return text != null ? text : values;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof AuditValues other && Objects.equals(json(), other.json());
    }

    @Override
    public int hashCode() {
        return json().hashCode();
    }

    @Override
    public String toString() {
        return String.valueOf(json());
    }

    public static final class Builder {
        private final Map<String, Object> values = new LinkedHashMap<>();

        private Builder() {
        }

        public Builder put(String field, Object value) {
            Objects.requireNonNull(field, "field");
            if (values.containsKey(field)) {
                throw new IllegalArgumentException("audit value '" + field + "' given twice");
            }
            values.put(field, checked(field, value));
            return this;
        }

        public AuditValues build() {
            return new AuditValues(new LinkedHashMap<>(values), null);
        }
    }

    private static Object checked(String field, Object value) {
        if (value == null || value instanceof String || value instanceof Boolean
                || value instanceof AuditValues) {
            return value;
        }
        if (value instanceof BigDecimal || value instanceof BigInteger || value instanceof Long
                || value instanceof Integer || value instanceof Short || value instanceof Byte
                || value instanceof Double || value instanceof Float) {
            return value;
        }
        if (value instanceof Enum<?> e) {
            return e.name();
        }
        if (value instanceof UUID || value instanceof LocalDate || value instanceof LocalDateTime
                || value instanceof LocalTime || value instanceof Instant || value instanceof OffsetDateTime) {
            return value.toString();
        }
        if (value instanceof Collection<?> items) {
            List<Object> list = new ArrayList<>(items.size());
            int i = 0;
            for (Object item : items) {
                list.add(checked(field + "[" + i++ + "]", item));
            }
            return Collections.unmodifiableList(list);
        }
        throw new IllegalArgumentException("audit value '" + field + "' is a " + value.getClass().getName()
                + ": record its ids and fields, never an object (audit_log is append-only)");
    }
}
