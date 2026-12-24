package com.cba.accounting;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * A provisioning criteria as the API answers (wave 3c PR 1a). The entity was returned before: each band pointed back
 * at its criteria, so the list's JSON recursed until Jackson gave up, and the screen got broken JSON.
 */
public record ProvisioningCriteriaResponse(UUID id, String criteriaName, boolean active, List<Band> definitions,
                                           OffsetDateTime createdAt, OffsetDateTime updatedAt) {

    /** One age band, with its GL accounts by code and name. */
    @Schema(name = "ProvisioningCriteriaBand")
    public record Band(UUID id, String categoryName, int minAge, int maxAge, BigDecimal provisionPercentage,
                       UUID liabilityAccountId, String liabilityAccountCode, String liabilityAccountName,
                       UUID expenseAccountId, String expenseAccountCode, String expenseAccountName) {}
}
