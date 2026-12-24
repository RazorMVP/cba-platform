package com.cba.accounting;

import com.cba.audit.AuditLogService;
import com.cba.common.exception.CbaException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("ProvisioningCriteriaService — unit tests")
class ProvisioningCriteriaServiceTest {

    @Mock ProvisioningCriteriaRepository criteriaRepository;
    @Mock GlAccountRepository glAccountRepository;
    @Mock AuditLogService auditLogService;

    @InjectMocks ProvisioningCriteriaService service;

    private UUID criteriaId;
    private ProvisioningCriteria criteria;

    @BeforeEach
    void setUp() {
        criteriaId = UUID.randomUUID();
        criteria = new ProvisioningCriteria();
        criteria.setId(criteriaId);
        criteria.setCriteriaName("Standard Provisioning");
        criteria.setActive(true);
        criteria.setDefinitions(new ArrayList<>());
        when(criteriaRepository.findAll()).thenReturn(List.of(criteria));
        when(criteriaRepository.save(any())).thenAnswer(inv -> {
            ProvisioningCriteria c = inv.getArgument(0);
            if (c.getId() == null) c.setId(UUID.randomUUID());
            return c;
        });
        when(criteriaRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(glAccountRepository.findAllById(any())).thenReturn(List.of());
    }

    private static ProvisioningCriteriaService.DefinitionRequest band(String name, int min, int max, String pct) {
        return new ProvisioningCriteriaService.DefinitionRequest(name, min, max, new BigDecimal(pct), null, null);
    }

    private static ProvisioningCriteriaService.CreateCriteriaRequest req(String name, Boolean active,
            List<ProvisioningCriteriaService.DefinitionRequest> bands) {
        return new ProvisioningCriteriaService.CreateCriteriaRequest(name, active, bands);
    }

    private static String code(Throwable t) {
        return ((CbaException) t).getErrorCode();
    }

    @Nested
    @DisplayName("List and Get")
    class ListAndGet {

        @Test
        @DisplayName("listCriteria returns a page of responses")
        void listCriteria_returnsPage() {
            when(criteriaRepository.findAll(any(Pageable.class))).thenReturn(new PageImpl<>(List.of(criteria)));
            assertThat(service.listCriteria(Pageable.unpaged()).getContent())
                    .singleElement().extracting(ProvisioningCriteriaResponse::criteriaName).isEqualTo("Standard Provisioning");
        }

        @Test
        @DisplayName("getCriteria returns the criteria, or 404")
        void getCriteria() {
            when(criteriaRepository.findById(criteriaId)).thenReturn(Optional.of(criteria));
            assertThat(service.getCriteria(criteriaId).active()).isTrue();
            UUID missing = UUID.randomUUID();
            when(criteriaRepository.findById(missing)).thenReturn(Optional.empty());
            assertThatThrownBy(() -> service.getCriteria(missing)).isInstanceOf(CbaException.class);
        }
    }

    @Nested
    @DisplayName("Create")
    class Create {

        @Test
        @DisplayName("a new criteria starts inactive when active is left out")
        void startsInactive() {
            ProvisioningCriteriaResponse r = service.createCriteria(req("Draft", null, List.of(band("A", 0, 30, "1.00"))));
            assertThat(r.active()).isFalse();
            assertThat(criteria.isActive()).as("the one in force is untouched").isTrue();
        }

        @Test
        @DisplayName("active=true makes it the one in force and switches the other off")
        void activates() {
            ProvisioningCriteriaResponse r = service.createCriteria(req("Bank", true, List.of(band("A", 0, 30, "1.00"))));
            assertThat(r.active()).isTrue();
            assertThat(criteria.isActive()).isFalse();
        }

        @Test
        @DisplayName("bands: at least one, from ≤ to, 0–100 %, no overlap")
        void bands() {
            assertThatThrownBy(() -> service.createCriteria(req("None", null, null)))
                    .satisfies(t -> assertThat(code(t)).isEqualTo("INVALID_PROVISIONING_BAND"));
            assertThatThrownBy(() -> service.createCriteria(req("Back", null, List.of(band("A", 90, 30, "1")))))
                    .satisfies(t -> assertThat(code(t)).isEqualTo("INVALID_PROVISIONING_BAND"));
            assertThatThrownBy(() -> service.createCriteria(req("Big", null, List.of(band("A", 0, 30, "100.01")))))
                    .satisfies(t -> assertThat(code(t)).isEqualTo("INVALID_PROVISIONING_BAND"));
            assertThatThrownBy(() -> service.createCriteria(req("Over", null,
                    List.of(band("A", 0, 90, "2"), band("B", 90, 180, "10")))))
                    .satisfies(t -> assertThat(code(t)).isEqualTo("INVALID_PROVISIONING_BAND"));
            assertThatCode(() -> service.createCriteria(req("CBN-like", null,
                    List.of(band("A", 0, 90, "2"), band("B", 91, 180, "10"))))).doesNotThrowAnyException();
        }

        @Test
        @DisplayName("names are unique")
        void uniqueName() {
            assertThatThrownBy(() -> service.createCriteria(req("standard provisioning", null, List.of(band("A", 0, 30, "1")))))
                    .satisfies(t -> assertThat(code(t)).isEqualTo("CRITERIA_NAME_EXISTS"));
        }
    }

    @Nested
    @DisplayName("Update and Delete")
    class UpdateAndDelete {

        @Test
        @DisplayName("an edit that leaves active out keeps it, and replaces the bands")
        void keepsActive() {
            when(criteriaRepository.findById(criteriaId)).thenReturn(Optional.of(criteria));
            ProvisioningCriteriaResponse r = service.updateCriteria(criteriaId,
                    req("Standard Provisioning", null, List.of(band("A", 0, 30, "1"))));
            assertThat(r.active()).isTrue();
            assertThat(r.definitions()).hasSize(1);
        }

        @Test
        @DisplayName("the criteria in force can't be switched off or deleted")
        void inForce() {
            when(criteriaRepository.findById(criteriaId)).thenReturn(Optional.of(criteria));
            assertThatThrownBy(() -> service.updateCriteria(criteriaId,
                    req("Standard Provisioning", false, List.of(band("A", 0, 30, "1")))))
                    .satisfies(t -> assertThat(code(t)).isEqualTo("PROVISIONING_CRITERIA_REQUIRED"));
            assertThatThrownBy(() -> service.deleteCriteria(criteriaId))
                    .satisfies(t -> assertThat(code(t)).isEqualTo("PROVISIONING_CRITERIA_REQUIRED"));
            verify(criteriaRepository, never()).delete(any());
        }

        @Test
        @DisplayName("an inactive criteria can be deleted")
        void deleteInactive() {
            criteria.setActive(false);
            when(criteriaRepository.findById(criteriaId)).thenReturn(Optional.of(criteria));
            assertThatCode(() -> service.deleteCriteria(criteriaId)).doesNotThrowAnyException();
            verify(criteriaRepository).delete(criteria);
        }
    }
}
