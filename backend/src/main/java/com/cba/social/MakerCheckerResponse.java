package com.cba.social;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * A maker-checker entry as the API returns it. {@code madeBy} and {@code checkedBy} are the
 * signed-in users who made and decided the request (entries from before V72 read
 * {@code unverified:<id>} — those ids came from the client and were never checked). The command
 * is returned so the checker can see what they are approving; the endpoints are staff-only.
 */
@Schema(name = "MakerCheckerResponse")
public record MakerCheckerResponse(
        UUID id,
        String actionName,
        String entityName,
        UUID entityId,
        String commandAsJson,
        MakerChecker.Status status,
        String madeBy,
        OffsetDateTime madeOnDate,
        String checkedBy,
        OffsetDateTime checkedOnDate,
        String processingResult) {

    public static MakerCheckerResponse from(MakerChecker mc) {
        return new MakerCheckerResponse(mc.getId(), mc.getActionName(), mc.getEntityName(), mc.getEntityId(),
                mc.getCommandAsJson(), mc.getStatus(), mc.getMadeBy(), mc.getMadeOnDate(),
                mc.getCheckedBy(), mc.getCheckedOnDate(), mc.getProcessingResult());
    }
}
