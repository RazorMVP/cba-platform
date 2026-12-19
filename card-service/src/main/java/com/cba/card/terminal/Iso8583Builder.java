package com.cba.card.terminal;

import com.cba.card.common.BankTime;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.BitSet;
import java.util.HexFormat;

/**
 * Minimal ISO 8583-1987 message builder for the terminal simulator.
 *
 * <p>Builds LLVAR/fixed-length DE fields using a simple byte-array approach —
 * no jPOS dependency needed in card-service (jPOS lives in fep-service).
 *
 * <p>Supported MTIs: 0100 (authorization), 0200 (financial), 0400 (reversal),
 * 0800 (network management).
 *
 * <p>Fields are encoded per ISO 8583-1987 conventions:
 * <ul>
 *   <li>Numeric/fixed: right-justified, zero-padded, ASCII</li>
 *   <li>LLVAR (DE 2, 35, 43): 2-digit ASCII length prefix + ASCII value</li>
 *   <li>Binary/hex (DE 52, 55): raw bytes</li>
 *   <li>Bitmap: 8-byte primary bitmap (no secondary for these DEs)</li>
 * </ul>
 */
public class Iso8583Builder {

    // DE usage: 2,3,4,7,11,12,13,14,18,22,37,39,41,42,43,49
    // These all fit in the primary bitmap (DEs 1-64).

    private final StringBuilder body = new StringBuilder();
    private final BitSet bitmap = new BitSet(64);
    private final String mti;

    // Field buffers (indexed 1-64, we only use a subset)
    private final String[] fields = new String[65];

    public Iso8583Builder(String mti) {
        this.mti = mti; // e.g. "0100"
    }

    /** Sets a field value and marks its bit in the bitmap. */
    public Iso8583Builder set(int de, String value) {
        fields[de] = value;
        bitmap.set(de - 1); // BitSet is 0-indexed; DE1=bit0
        return this;
    }

    /**
     * Builds the complete ISO 8583 message as raw bytes.
     *
     * <p>Layout: [4 bytes MTI ASCII] [8 bytes primary bitmap] [DE fields...]
     */
    public byte[] build() {
        StringBuilder out = new StringBuilder();

        // MTI (4 ASCII digits)
        out.append(mti);

        // Primary bitmap (8 bytes = 64 bits, hex-encoded as 16 ASCII chars for simplicity)
        // We'll use a binary bitmap (8 raw bytes)
        byte[] bitmapBytes = toByteArray(bitmap);
        // Append bitmap as raw bytes — need to build as byte array overall

        // Build field data as ASCII string first, then concat
        StringBuilder fieldData = new StringBuilder();
        for (int de = 2; de <= 64; de++) {
            if (bitmap.get(de - 1) && fields[de] != null) {
                fieldData.append(fields[de]);
            }
        }

        // Assemble: 4 bytes MTI + 8 bytes bitmap + field bytes
        byte[] mtiBytes     = mti.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] fieldBytes   = fieldData.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII);

        byte[] result = new byte[4 + 8 + fieldBytes.length];
        System.arraycopy(mtiBytes, 0, result, 0, 4);
        System.arraycopy(bitmapBytes, 0, result, 4, 8);
        System.arraycopy(fieldBytes, 0, result, 12, fieldBytes.length);
        return result;
    }

    /** Returns the current MTI. */
    public String getMti() { return mti; }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static byte[] toByteArray(BitSet bits) {
        byte[] bytes = new byte[8];
        for (int i = 0; i < 64; i++) {
            if (bits.get(i)) {
                bytes[i / 8] |= (byte) (0x80 >> (i % 8));
            }
        }
        return bytes;
    }

    /** Formats a major-units amount to the 12-digit DE4/DE6 numeric string, assuming 2 decimal places. */
    public static String formatAmount(BigDecimal amount) {
        return formatAmount(amount, 2);
    }

    /**
     * Formats a major-units amount to the 12-digit numeric string in minor units of a currency with
     * {@code fractionDigits} decimal places (JPY 0, USD 2, BHD 3).
     */
    public static String formatAmount(BigDecimal amount, int fractionDigits) {
        if (amount == null) return "000000000000";
        long minor = amount.movePointRight(Math.max(fractionDigits, 0)).longValue();
        return String.format("%012d", minor);
    }

    /** Decimal places of an ISO 4217 numeric (or alphabetic) currency code; 2 when unknown. */
    public static int fractionDigits(String currencyCode) {
        java.util.Currency c = com.cba.card.auth.CardAuthorizationService.currency(currencyCode);
        return c == null || c.getDefaultFractionDigits() < 0 ? 2 : c.getDefaultFractionDigits();
    }

    /** Formats DE7 Transmission Date Time (MMDDHHmmss) — GMT in ISO 8583, never the bank's local time (Z.2). */
    public static String transmissionDateTime() {
        return BankTime.utcNow().format(DateTimeFormatter.ofPattern("MMddHHmmss"));
    }

    /** Formats DE12 Local Transaction Time (HHmmss) — the bank's local time. */
    public static String localTime() {
        return BankTime.localNow().format(DateTimeFormatter.ofPattern("HHmmss"));
    }

    /** Formats DE13 Local Transaction Date (MMDD) — the bank's local date. */
    public static String localDate() {
        return BankTime.localNow().format(DateTimeFormatter.ofPattern("MMdd"));
    }

    /**
     * A 12-character RRN (DE37): last digit of the year, day of the year, hour, then the 6-digit STAN — the
     * usual acquirer layout. The STAN comes from a database sequence (2.1), so two transactions in the same
     * hour never share an RRN; it was the clock in milliseconds, which repeated within a millisecond.
     */
    public static String rrn(String stan, LocalDateTime at) {
        if (stan == null || !stan.matches("\\d{6}")) throw new IllegalArgumentException("STAN must be 6 digits");
        return String.format("%d%03d%02d", at.getYear() % 10, at.getDayOfYear(), at.getHour()) + stan;
    }

    /** Wraps value as LLVAR (2-digit ASCII length + value). */
    public static String llvar(String value) {
        return String.format("%02d", value.length()) + value;
    }
}
