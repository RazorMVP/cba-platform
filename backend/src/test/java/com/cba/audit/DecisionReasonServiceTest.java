package com.cba.audit;

import com.cba.common.exception.CbaException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("DecisionReasonService — reasons kept apart from the audit log, and erasable")
class DecisionReasonServiceTest {

    @Mock DecisionReasonRepository repository;
    @Mock AuditLogService auditLogService;
    @Mock JdbcTemplate jdbc;

    private DecisionReasonService service;

    @BeforeEach
    void setUp() {
        service = new DecisionReasonService(repository, auditLogService, () -> Optional.of("admin.ade"), jdbc);
    }

    private DecisionReason stored(String type, String action, String reason) {
        DecisionReason r = new DecisionReason();
        r.setId(UUID.randomUUID());
        r.setEntityType(type);
        r.setEntityId(UUID.randomUUID().toString());
        r.setAction(action);
        r.setReason(reason);
        r.setGivenBy("teller.bola");
        return r;
    }

    @Test
    @DisplayName("record stores the reason exactly as given, with who gave it, and returns its id")
    void record() {
        when(repository.save(any())).thenAnswer(inv -> {
            DecisionReason r = inv.getArgument(0);
            r.setId(UUID.randomUUID());
            return r;
        });

        UUID id = service.record("LOAN", "L1", "REJECTED", " customer withdrew ");

        assertThat(id).isNotNull();
        ArgumentCaptor<DecisionReason> saved = ArgumentCaptor.forClass(DecisionReason.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getReason()).isEqualTo(" customer withdrew ");
        assertThat(saved.getValue().getGivenBy()).isEqualTo("admin.ade");
        assertThat(saved.getValue().getEntityType()).isEqualTo("LOAN");
    }

    @Test
    @DisplayName("no reason, or a blank one → nothing stored, null id")
    void blank() {
        assertThat(service.record("LOAN", "L1", "REJECTED", null)).isNull();
        assertThat(service.record("LOAN", "L1", "REJECTED", "  ")).isNull();
        verifyNoInteractions(repository);
    }

    @Test
    @DisplayName("redact removes the text, keeps who/when, clears the copy on the decision's row, audits without the text")
    void redact() {
        DecisionReason r = stored("ACCOUNT_HOLD", "HOLD_PLACED", "son of the holder disputes it");
        when(repository.findById(r.getId())).thenReturn(Optional.of(r));
        when(repository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(jdbc.update(contains("account_holds"), eq(r.getEntityId()), eq("son of the holder disputes it"))).thenReturn(1);

        DecisionReason out = service.redact(r.getId(), RedactionBasis.DATA_SUBJECT_REQUEST, "DPO-2026/17");

        assertThat(out.getReason()).isNull();
        assertThat(out.isRedacted()).isTrue();
        assertThat(out.getRedactedBy()).isEqualTo("admin.ade");
        assertThat(out.getRedactionBasis()).isEqualTo(RedactionBasis.DATA_SUBJECT_REQUEST);
        assertThat(out.getGivenBy()).isEqualTo("teller.bola");
        ArgumentCaptor<AuditValues> audit = ArgumentCaptor.forClass(AuditValues.class);
        verify(auditLogService).log(eq("DecisionReason"), eq(r.getId().toString()), eq("REDACT"),
                org.mockito.ArgumentMatchers.<AuditValues>isNull(), audit.capture());
        assertThat(audit.getValue().get("copyCleared")).isEqualTo(true);
        assertThat(audit.getValue().get("basis")).isEqualTo("DATA_SUBJECT_REQUEST");
        assertThat(audit.getValue().toString()).doesNotContain("son of the holder");
    }

    @Test
    @DisplayName("a decision with no copy (loan reject) is redacted without touching other tables")
    void redactWithoutCopy() {
        DecisionReason r = stored("LOAN", "REJECTED", "duplicate application");
        when(repository.findById(r.getId())).thenReturn(Optional.of(r));
        when(repository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.redact(r.getId(), RedactionBasis.RECORDED_IN_ERROR, null);

        verifyNoInteractions(jdbc);
        assertThat(r.getReason()).isNull();
    }

    @Test
    @DisplayName("already redacted → 409 ALREADY_REDACTED")
    void twice() {
        DecisionReason r = stored("LOAN", "REJECTED", "x");
        r.setReason(null);
        r.setRedactedAt(java.time.OffsetDateTime.now());
        when(repository.findById(r.getId())).thenReturn(Optional.of(r));

        assertThatThrownBy(() -> service.redact(r.getId(), RedactionBasis.DPO_INSTRUCTION, null))
                .isInstanceOfSatisfying(CbaException.class, e -> assertThat(e.getErrorCode()).isEqualTo("ALREADY_REDACTED"));
        verify(repository, never()).save(any());
    }

    @Test
    @DisplayName("basis is required; the reference must be a ticket number, not free text")
    void validation() {
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> service.redact(id, null, null))
                .isInstanceOfSatisfying(CbaException.class, e -> assertThat(e.getErrorCode()).isEqualTo("REDACTION_BASIS_REQUIRED"));
        assertThatThrownBy(() -> service.redact(id, RedactionBasis.DPO_INSTRUCTION, "asked by Mrs Bello on the phone"))
                .isInstanceOfSatisfying(CbaException.class, e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_REFERENCE"));
        verifyNoInteractions(repository);
    }
}
