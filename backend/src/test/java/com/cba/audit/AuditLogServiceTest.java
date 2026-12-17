package com.cba.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@DisplayName("AuditLogService — what each overload stores")
class AuditLogServiceTest {

    private final AuditLogRepository repository = mock(AuditLogRepository.class);
    private final AuditLogService service = new AuditLogService(repository, new ObjectMapper().findAndRegisterModules());

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private AuditLog saved() {
        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(repository).save(captor.capture());
        return captor.getValue();
    }

    @Test
    @DisplayName("text values are stored as JSON strings, as before")
    void text() {
        service.log("ACCOUNT", "a1", "APPROVED", "SUBMITTED", "APPROVED");
        AuditLog row = saved();
        assertThat(row.getOldValues()).isEqualTo("\"SUBMITTED\"");
        assertThat(row.getNewValues()).isEqualTo("\"APPROVED\"");
        assertThat(row.getChangedBy()).isEqualTo("system");
    }

    @Test
    @DisplayName("AuditValues are stored as JSON objects; a text old value stays a JSON string")
    void values() {
        service.log("LOAN", "l1", "REJECTED", AuditValues.text("SUBMITTED"),
                AuditValues.of("status", "REJECTED", "reason", "duplicate"));
        AuditLog row = saved();
        assertThat(row.getOldValues()).isEqualTo("\"SUBMITTED\"");
        assertThat(row.getNewValues()).isEqualTo("{\"status\":\"REJECTED\",\"reason\":\"duplicate\"}");
    }

    @Test
    @DisplayName("the three-argument form records the action with no values")
    void noValues() {
        service.log("STAFF", "s1", "DEACTIVATED");
        AuditLog row = saved();
        assertThat(row.getAction()).isEqualTo("DEACTIVATED");
        assertThat(row.getOldValues()).isNull();
        assertThat(row.getNewValues()).isNull();
    }
}
