package com.cba.accounting;

import java.util.UUID;

/**
 * A financial activity → GL account mapping as the API answers (wave 3c PR 1a). The entity was returned before, with
 * the GL account nested, while the screen reads {@code glCode} / {@code glAccountName} — its columns were blank and
 * Edit opened with no account selected.
 */
public record FinancialActivityAccountResponse(UUID id, FinancialActivityAccount.FinancialActivity financialActivity,
                                               UUID glAccountId, String glCode, String glAccountName,
                                               GlAccount.AccountType glAccountType) {

    /** Call inside a transaction: reads the GL account. */
    static FinancialActivityAccountResponse from(FinancialActivityAccount m) {
        GlAccount gl = m.getGlAccount();
        return new FinancialActivityAccountResponse(m.getId(), m.getFinancialActivity(), gl.getId(), gl.getGlCode(),
                gl.getName(), gl.getAccountType());
    }
}
