package com.cba.audit;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * The reason a staff member gave for a decision — kept here, not in the append-only audit log, so it
 * can be erased (V73). The audit entry of the decision records this row's id as {@code reasonId}.
 * Redacting removes the text and keeps who gave it, when, and who redacted it and why.
 */
@Entity
@Table(name = "decision_reasons")
@Getter @Setter @NoArgsConstructor
public class DecisionReason {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "entity_type", nullable = false, updatable = false, length = 50)
    private String entityType;

    @Column(name = "entity_id", nullable = false, updatable = false, length = 100)
    private String entityId;

    @Column(nullable = false, updatable = false, length = 50)
    private String action;

    @Column(columnDefinition = "TEXT")
    private String reason;

    @Column(name = "given_by", nullable = false, updatable = false, length = 100)
    private String givenBy;

    @Column(name = "given_at", nullable = false, updatable = false)
    private OffsetDateTime givenAt = OffsetDateTime.now();

    @Column(name = "redacted_at")
    private OffsetDateTime redactedAt;

    @Column(name = "redacted_by", length = 100)
    private String redactedBy;

    @Enumerated(EnumType.STRING)
    @Column(name = "redaction_basis", length = 30)
    private RedactionBasis redactionBasis;

    @Column(name = "redaction_reference", length = 64)
    private String redactionReference;

    @Version
    private Long version;

    public boolean isRedacted() {
        return redactedAt != null;
    }
}
