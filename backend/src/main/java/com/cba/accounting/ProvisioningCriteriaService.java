package com.cba.accounting;

import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
public class ProvisioningCriteriaService {

    public record DefinitionRequest(
        String categoryName,
        int minAge,
        int maxAge,
        BigDecimal provisionPercentage,
        UUID liabilityAccountId,
        UUID expenseAccountId
    ) {}

    /**
     * {@code active} left out: a new criteria starts inactive, an edit keeps it (it was a primitive, so every save
     * that left it out — the screen always did — switched the criteria off). {@code true} makes it the one in force
     * and switches the others off.
     */
    public record CreateCriteriaRequest(
        String criteriaName,
        Boolean active,
        List<DefinitionRequest> definitions
    ) {}

    private final ProvisioningCriteriaRepository criteriaRepository;
    private final GlAccountRepository            glAccountRepository;
    private final AuditLogService                auditLogService;

    @Transactional(readOnly = true)
    public Page<ProvisioningCriteriaResponse> listCriteria(Pageable p) {
        return criteriaRepository.findAll(p).map(this::toResponse);
    }

    @Transactional(readOnly = true)
    public ProvisioningCriteriaResponse getCriteria(UUID id) {
        return toResponse(load(id));
    }

    @Transactional
    public ProvisioningCriteriaResponse createCriteria(CreateCriteriaRequest req) {
        validate(req, null);
        ProvisioningCriteria pc = new ProvisioningCriteria();
        pc.setActive(false);
        applyRequest(pc, req);
        ProvisioningCriteria saved = criteriaRepository.save(pc);
        if (Boolean.TRUE.equals(req.active())) activate(saved);
        auditLogService.log("ProvisioningCriteria", saved.getId().toString(), "CREATE", null, auditOf(saved));
        return toResponse(saved);
    }

    @Transactional
    public ProvisioningCriteriaResponse updateCriteria(UUID id, CreateCriteriaRequest req) {
        ProvisioningCriteria pc = load(id);
        validate(req, id);
        if (Boolean.FALSE.equals(req.active()) && pc.isActive()) {
            throw inForce(pc);
        }
        AuditValues before = auditOf(pc);
        pc.getDefinitions().clear();
        // Flush the cleared bands first: the new ones would otherwise be inserted before the old are deleted.
        criteriaRepository.saveAndFlush(pc);
        applyRequest(pc, req);
        ProvisioningCriteria saved = criteriaRepository.save(pc);
        if (Boolean.TRUE.equals(req.active()) && !saved.isActive()) activate(saved);
        auditLogService.log("ProvisioningCriteria", id.toString(), "UPDATE", before, auditOf(saved));
        return toResponse(saved);
    }

    @Transactional
    public void deleteCriteria(UUID id) {
        ProvisioningCriteria pc = load(id);
        if (pc.isActive()) throw inForce(pc);
        criteriaRepository.delete(pc);
        auditLogService.log("ProvisioningCriteria", id.toString(), "DELETE");
    }

    /**
     * Makes {@code pc} the criteria in force and switches every other one off, in one transaction. The nightly
     * loanImpairmentJob measures the CBN prudential provision with exactly one active criteria and fails every loan
     * with none or two ({@code LoanImpairmentService.activeCriteria}).
     */
    private void activate(ProvisioningCriteria pc) {
        for (ProvisioningCriteria other : criteriaRepository.findAll()) {
            if (other.isActive() && !other.getId().equals(pc.getId())) {
                other.setActive(false);
                criteriaRepository.save(other);
                auditLogService.log("ProvisioningCriteria", other.getId().toString(), "DEACTIVATE", null,
                        AuditValues.of("criteriaName", other.getCriteriaName(), "replacedBy", pc.getId()));
            }
        }
        pc.setActive(true);
        criteriaRepository.save(pc);
    }

    private static CbaException inForce(ProvisioningCriteria pc) {
        return CbaException.conflict("PROVISIONING_CRITERIA_REQUIRED", "'" + pc.getCriteriaName()
                + "' is the provisioning criteria in force: the nightly impairment run needs exactly one. Activate "
                + "another criteria (that switches this one off), then change or delete it.");
    }

    /** Name present and unique; at least one band; each from ≤ to, 0–100 %; bands don't overlap. */
    private void validate(CreateCriteriaRequest req, UUID id) {
        if (req.criteriaName() == null || req.criteriaName().isBlank()) {
            throw CbaException.badRequest("CRITERIA_NAME_REQUIRED", "criteriaName is required");
        }
        criteriaRepository.findAll().stream()
                .filter(c -> c.getCriteriaName().equalsIgnoreCase(req.criteriaName().trim()) && !c.getId().equals(id))
                .findFirst()
                .ifPresent(c -> {
                    throw CbaException.conflict("CRITERIA_NAME_EXISTS", "A criteria named '" + c.getCriteriaName()
                            + "' already exists");
                });
        List<DefinitionRequest> bands = req.definitions() == null ? List.of() : req.definitions();
        if (bands.isEmpty()) throw band("at least one band is required");
        for (DefinitionRequest d : bands) {
            BigDecimal pct = d.provisionPercentage() == null ? BigDecimal.ZERO : d.provisionPercentage();
            if (d.minAge() < 0 || d.minAge() > d.maxAge()) {
                throw band("'" + d.categoryName() + "' runs from day " + d.minAge() + " to day " + d.maxAge()
                        + ": the start must be 0 or more and not after the end");
            }
            if (pct.signum() < 0 || pct.compareTo(BigDecimal.valueOf(100)) > 0) {
                throw band("'" + d.categoryName() + "' provisions " + pct.toPlainString() + " %: use 0–100");
            }
        }
        List<DefinitionRequest> sorted = bands.stream().sorted(Comparator.comparingInt(DefinitionRequest::minAge)).toList();
        for (int i = 1; i < sorted.size(); i++) {
            DefinitionRequest prev = sorted.get(i - 1);
            DefinitionRequest next = sorted.get(i);
            if (next.minAge() <= prev.maxAge()) {
                throw band("'" + prev.categoryName() + "' (to day " + prev.maxAge() + ") and '" + next.categoryName()
                        + "' (from day " + next.minAge() + ") overlap: a loan must fall in one band");
            }
        }
    }

    private static CbaException band(String message) {
        return CbaException.badRequest("INVALID_PROVISIONING_BAND", message);
    }

    private ProvisioningCriteria load(UUID id) {
        return criteriaRepository.findById(id)
            .orElseThrow(() -> CbaException.notFound("ProvisioningCriteria", id));
    }

    private ProvisioningCriteriaResponse toResponse(ProvisioningCriteria pc) {
        Map<UUID, GlAccount> accounts = glAccountRepository.findAllById(pc.getDefinitions().stream()
                        .flatMap(d -> Stream.of(d.getLiabilityAccountId(), d.getExpenseAccountId()))
                        .filter(Objects::nonNull).distinct().toList())
                .stream().collect(Collectors.toMap(GlAccount::getId, Function.identity()));
        List<ProvisioningCriteriaResponse.Band> bands = pc.getDefinitions().stream()
                .sorted(Comparator.comparingInt(ProvisioningCriteriaDefinition::getMinAge))
                .map(d -> {
                    GlAccount l = d.getLiabilityAccountId() == null ? null : accounts.get(d.getLiabilityAccountId());
                    GlAccount e = d.getExpenseAccountId() == null ? null : accounts.get(d.getExpenseAccountId());
                    return new ProvisioningCriteriaResponse.Band(d.getId(), d.getCategoryName(), d.getMinAge(),
                            d.getMaxAge(), d.getProvisionPercentage(),
                            d.getLiabilityAccountId(), l == null ? null : l.getGlCode(), l == null ? null : l.getName(),
                            d.getExpenseAccountId(), e == null ? null : e.getGlCode(), e == null ? null : e.getName());
                })
                .toList();
        return new ProvisioningCriteriaResponse(pc.getId(), pc.getCriteriaName(), pc.isActive(), bands,
                pc.getCreatedAt(), pc.getUpdatedAt());
    }

    private void applyRequest(ProvisioningCriteria pc, CreateCriteriaRequest req) {
        pc.setCriteriaName(req.criteriaName().trim());
        if (req.definitions() != null) {
            for (DefinitionRequest d : req.definitions()) {
                ProvisioningCriteriaDefinition def = new ProvisioningCriteriaDefinition();
                def.setCriteria(pc);
                def.setCategoryName(d.categoryName());
                def.setMinAge(d.minAge());
                def.setMaxAge(d.maxAge());
                def.setProvisionPercentage(d.provisionPercentage() != null
                    ? d.provisionPercentage() : BigDecimal.ZERO);
                def.setLiabilityAccountId(d.liabilityAccountId());
                def.setExpenseAccountId(d.expenseAccountId());
                pc.getDefinitions().add(def);
            }
        }
    }

    // ── Audit values: facts only, never the entity (audit_log is append-only) ──

    private static AuditValues auditOf(ProvisioningCriteria e) {
        return AuditValues.builder()
                .put("criteriaName", e.getCriteriaName())
                .put("active", e.isActive())
                .put("definitions", e.getDefinitions() == null ? null : e.getDefinitions().stream().map(d -> AuditValues.of("categoryName", d.getCategoryName(), "minAge", d.getMinAge(), "maxAge", d.getMaxAge(), "provisionPercentage", d.getProvisionPercentage(), "liabilityAccountId", d.getLiabilityAccountId(), "expenseAccountId", d.getExpenseAccountId())).toList())
                .build();
    }
}
