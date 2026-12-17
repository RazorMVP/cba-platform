package com.cba.audit;

import com.cba.common.exception.CbaException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.AuditorAware;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Keeps the reasons staff give for decisions out of the append-only audit log (decision R.1,
 * cont. 102). A decision calls {@link #record} in its own transaction and puts the returned id in its
 * audit entry as {@code reasonId}; the text can later be redacted.
 */
@Service
@RequiredArgsConstructor
public class DecisionReasonService {

    /** A ticket or case number, not free text — it is recorded in the audit log. */
    private static final Pattern REFERENCE = Pattern.compile("[A-Za-z0-9._/#-]{1,64}");

    /**
     * Decisions that also keep the reason on their own row, for the screens. Redaction clears that
     * copy too — only while it still holds the same text (a later decision may have replaced it).
     * Keyed by "entityType/action"; each statement takes (entity id, reason).
     */
    private static final Map<String, String> COPIES = Map.of(
            "LOAN/WRITE_OFF",
                "UPDATE loans SET write_off_reason = NULL WHERE id = ?::uuid AND write_off_reason = ?",
            "PartnerOrganization/SUSPEND",
                "UPDATE partner_organizations SET suspension_reason = NULL WHERE id = ?::uuid AND suspension_reason = ?",
            "PAYMENT/EXTERNAL_PAYMENT_RETURNED",
                "UPDATE payments SET failure_reason = NULL WHERE id = ?::uuid AND failure_reason = ?",
            "PAYMENT/EXTERNAL_PAYMENT_FAILED",
                "UPDATE payments SET failure_reason = NULL WHERE id = ?::uuid AND failure_reason = ?",
            "ACCOUNT_HOLD/HOLD_PLACED",
                "UPDATE account_holds SET reason = '[redacted]' WHERE id = ?::uuid AND reason = ?");

    private final DecisionReasonRepository repository;
    private final AuditLogService auditLogService;
    private final AuditorAware<String> auditorAware;
    private final JdbcTemplate jdbc;

    /**
     * Stores the reason for a decision and returns its id for the audit entry, or null when no
     * reason was given. Joins the decision's transaction: a decision that rolls back keeps no reason.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID record(String entityType, String entityId, String action, String reason) {
        if (reason == null || reason.isBlank()) {
            return null;
        }
        DecisionReason r = new DecisionReason();
        r.setEntityType(entityType);
        r.setEntityId(entityId);
        r.setAction(action);
        r.setReason(reason);   // exactly as given: redaction matches the copy on the decision's own row by text
        r.setGivenBy(currentUser());
        return repository.save(r).getId();
    }

    @Transactional(readOnly = true)
    public DecisionReason get(UUID id) {
        return repository.findById(id).orElseThrow(() -> CbaException.notFound("DecisionReason", id));
    }

    @Transactional(readOnly = true)
    public List<DecisionReason> forEntity(String entityType, String entityId) {
        return repository.findByEntityTypeAndEntityIdOrderByGivenAtDesc(entityType, entityId);
    }

    /**
     * Removes the text of a reason (and of its copy on the decision's own row, if that still holds
     * it). Who gave it and when stay; who redacted it, when and on what basis are recorded here and
     * in the audit log — never the text.
     */
    @Transactional
    public DecisionReason redact(UUID id, RedactionBasis basis, String reference) {
        if (basis == null) {
            throw CbaException.badRequest("REDACTION_BASIS_REQUIRED",
                    "basis is required: DATA_SUBJECT_REQUEST, DPO_INSTRUCTION or RECORDED_IN_ERROR");
        }
        String ref = reference == null || reference.isBlank() ? null : reference.trim();
        if (ref != null && !REFERENCE.matcher(ref).matches()) {
            throw CbaException.badRequest("INVALID_REFERENCE",
                    "reference must be a ticket or case number: letters, digits and . _ / # - only, up to 64");
        }
        DecisionReason r = get(id);
        if (r.isRedacted()) {
            throw CbaException.conflict("ALREADY_REDACTED", "This reason has already been redacted");
        }
        String copySql = COPIES.get(r.getEntityType() + "/" + r.getAction());
        boolean copyCleared = copySql != null && jdbc.update(copySql, r.getEntityId(), r.getReason()) > 0;

        r.setReason(null);
        r.setRedactedAt(OffsetDateTime.now());
        r.setRedactedBy(currentUser());
        r.setRedactionBasis(basis);
        r.setRedactionReference(ref);
        DecisionReason saved = repository.save(r);
        auditLogService.log("DecisionReason", id.toString(), "REDACT", null, AuditValues.builder()
                .put("entityType", r.getEntityType()).put("entityId", r.getEntityId()).put("action", r.getAction())
                .put("basis", basis).put("reference", ref).put("copyCleared", copyCleared).build());
        return saved;
    }

    private String currentUser() {
        return auditorAware.getCurrentAuditor().filter(u -> !u.isBlank()).orElse("system");
    }
}
