package com.cba.accounting;

import java.time.LocalDate;
import java.util.UUID;

/**
 * A GL closure as the API answers (wave 3c PR 1a): the office by id and name. The entity was returned before, with a
 * lazy office, while the screen reads {@code officeName}.
 */
public record GlClosureResponse(UUID id, UUID officeId, String officeName, LocalDate closingDate, String closedBy,
                                String comments) {

    /** Call inside a transaction: reads the office's name. */
    static GlClosureResponse from(GlClosure c) {
        return new GlClosureResponse(c.getId(), c.getOffice().getId(), c.getOffice().getName(), c.getClosingDate(),
                c.getClosedBy(), c.getComments());
    }
}
