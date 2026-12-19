package com.cba.common.reference;

/**
 * Each business reference the platform issues: the database sequence it is drawn from (V74), its
 * prefix and the width it is zero-padded to. Numbers grow past the width rather than wrap.
 *
 * <p>The four hold kinds share one sequence: they are all {@code account_holds.reference_number},
 * told apart by prefix.
 */
public enum ReferenceKind {

    CUSTOMER("customer_number_seq", "CUST-", 6),
    LOAN("loan_number_seq", "001-LN-", 7),
    PAYMENT("payment_reference_seq", "PAY-", 6),
    EXTERNAL_PAYMENT("external_payment_reference_seq", "EXT-", 8),
    TRANSACTION("transaction_reference_seq", "TXN-", 8),
    /** An account hold placed by staff. */
    HOLD("hold_reference_seq", "HLD-", 8),
    /** A card authorization's hold. */
    CARD_HOLD("hold_reference_seq", "CHD-", 8),
    /** A single-message (0200) card debit, kept as a captured hold for idempotency. */
    CARD_DEBIT("hold_reference_seq", "CDB-", 8),
    /** The released tombstone for a card reference the backend never saw. */
    CARD_RELEASE_TOMBSTONE("hold_reference_seq", "CRV-", 8),
    TELLER_CASH("cash_reference_seq", "CASH-", 8),
    FRAUD_CASE("fraud_case_number_seq", "CASE-", 6),
    /** A fixed deposit account (V76, A.1). */
    FIXED_DEPOSIT("fixed_deposit_number_seq", "001-FD-", 7),
    /** A recurring deposit account (V76, A.1). */
    RECURRING_DEPOSIT("recurring_deposit_number_seq", "001-RD-", 7),
    /** A share account (V76, A.1). */
    SHARE_ACCOUNT("share_account_number_seq", "001-SH-", 7);

    private final String sequence;
    private final String prefix;
    private final int width;

    ReferenceKind(String sequence, String prefix, int width) {
        this.sequence = sequence;
        this.prefix = prefix;
        this.width = width;
    }

    public String sequence() {
        return sequence;
    }

    /** The reference for sequence value {@code n}: prefix + n, zero-padded to the width. */
    public String format(long n) {
        if (n < 1) throw new IllegalArgumentException("sequence value must be positive: " + n);
        return prefix + String.format("%0" + width + "d", n);
    }
}
