package com.cba.audit;

import java.time.OffsetDateTime;
import java.util.UUID;

/** A decision reason as the API returns it; {@code reason} is null once redacted. */
public record DecisionReasonResponse(
        UUID id,
        String entityType,
        String entityId,
        String action,
        String reason,
        String givenBy,
        OffsetDateTime givenAt,
        boolean redacted,
        OffsetDateTime redactedAt,
        String redactedBy,
        RedactionBasis redactionBasis,
        String redactionReference) {

    public static DecisionReasonResponse from(DecisionReason r) {
        return new DecisionReasonResponse(r.getId(), r.getEntityType(), r.getEntityId(), r.getAction(),
                r.getReason(), r.getGivenBy(), r.getGivenAt(), r.isRedacted(), r.getRedactedAt(),
                r.getRedactedBy(), r.getRedactionBasis(), r.getRedactionReference());
    }
}
