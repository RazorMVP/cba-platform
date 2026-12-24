package com.cba.accounting;

import java.util.UUID;

/**
 * A GL account as the API answers (wave 3c PR 1a): the parent by id, code and name. The entity was returned before,
 * with its parent as a nested lazy object, while the screens read {@code parentId} / {@code parentName}.
 */
public record GlAccountResponse(
        UUID id,
        String glCode,
        String name,
        GlAccount.AccountType accountType,
        GlAccount.Usage usage,
        UUID parentId,
        String parentGlCode,
        String parentName,
        String description,
        boolean disabled,
        boolean manualEntriesAllowed) {

    /** Call inside a transaction: reads the parent's code and name. */
    static GlAccountResponse from(GlAccount a) {
        GlAccount p = a.getParent();
        return new GlAccountResponse(a.getId(), a.getGlCode(), a.getName(), a.getAccountType(), a.getUsage(),
                p == null ? null : p.getId(), p == null ? null : p.getGlCode(), p == null ? null : p.getName(),
                a.getDescription(), a.isDisabled(), a.isManualEntriesAllowed());
    }
}
