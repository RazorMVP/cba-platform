package com.cba.account;

public enum TransactionType {
    DEPOSIT,
    WITHDRAWAL,
    TRANSFER_DEBIT,
    TRANSFER_CREDIT,
    LOAN_DISBURSEMENT,
    LOAN_REPAYMENT,
    INTEREST_CREDIT,
    FEE_CHARGE,
    REVERSAL,
    /** A card purchase cleared against its authorization hold. */
    CARD_PURCHASE,
    /** ATM cash (single-message 0200), debited at approval. */
    CARD_CASH_WITHDRAWAL,
    /** A completed card debit reversed back to the account. */
    CARD_REFUND,
    /** Money moved from the account to the customer's prepaid card wallet (backlog 15c). */
    PREPAID_CARD_LOAD,
    /** A prepaid card wallet balance redeemed back to the account. */
    PREPAID_CARD_UNLOAD,
    /** A term deposit's principal moved in from the customer's own account when it is activated (PR 3a, D5a). */
    TERM_DEPOSIT_FUNDING,
    /** A term deposit's interest paid to the account at maturity (PR 3b): DR 2003 Interest Payable. */
    TERM_INTEREST_CREDIT,
    /** Withholding tax taken from deposit interest when it is paid (PR 3b, D4a): CR 2600. */
    WITHHOLDING_TAX,
    /** A matured term deposit's money moved to the account named in its maturity instruction (PR 3b). */
    MATURITY_TRANSFER,
    /** An instalment paid into a recurring deposit through {@code ?command=payInstalment} (PR 3e), on both sides. */
    RECURRING_DEPOSIT_INSTALMENT,
    /**
     * Pre-closure of a deposit that paid its interest out (deposit open items P3a): interest already paid above the
     * early-closure rate taken back from the deposit, DR the deposit / CR 2003.
     */
    TERM_INTEREST_RECOVERY,
    /** The withholding tax taken on that recovered interest given back: DR 2600 / CR the deposit (P3a). */
    WITHHOLDING_TAX_REFUND
}
