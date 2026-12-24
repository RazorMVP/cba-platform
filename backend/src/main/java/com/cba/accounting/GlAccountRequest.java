package com.cba.accounting;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * Body of {@code POST /api/v1/glaccounts} and {@code PUT /api/v1/glaccounts/{id}} (wave 3c PR 1a). {@code usage} left
 * out = DETAIL; {@code manualEntriesAllowed} left out = true on create, unchanged on edit.
 */
public record GlAccountRequest(
        @NotBlank @Size(max = 20) String glCode,
        @NotBlank @Size(max = 150) String name,
        @NotNull GlAccount.AccountType accountType,
        GlAccount.Usage usage,
        Boolean manualEntriesAllowed,
        String description,
        UUID parentId) {}
