package com.cba.accounting;

import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Financial activity → GL account mappings (moved out of the controller in wave 3c PR 1a, which also made the API
 * answer {@link FinancialActivityAccountResponse} instead of the entity).
 */
@Service
@RequiredArgsConstructor
public class FinancialActivityAccountService {

    private static final String AUDIT_TYPE = "FINANCIAL_ACTIVITY_ACCOUNT";

    private final FinancialActivityAccountRepository repository;
    private final GlAccountRepository glAccountRepository;
    private final AuditLogService auditLogService;

    @Transactional(readOnly = true)
    public List<FinancialActivityAccountResponse> list() {
        return repository.findAll().stream()
                .sorted(Comparator.comparing(m -> m.getFinancialActivity().name()))
                .map(FinancialActivityAccountResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public FinancialActivityAccountResponse get(UUID id) {
        return FinancialActivityAccountResponse.from(load(id));
    }

    @Transactional
    public FinancialActivityAccountResponse create(FinancialActivityAccount.FinancialActivity activity, UUID glAccountId) {
        FinancialActivityAccount m = new FinancialActivityAccount();
        m.setFinancialActivity(activity);
        m.setGlAccount(glAccount(glAccountId));
        FinancialActivityAccount saved = repository.save(m);
        auditLogService.log(AUDIT_TYPE, saved.getId().toString(), "CREATED", null, auditOf(saved));
        return FinancialActivityAccountResponse.from(saved);
    }

    @Transactional
    public FinancialActivityAccountResponse update(UUID id, FinancialActivityAccount.FinancialActivity activity,
                                                   UUID glAccountId) {
        FinancialActivityAccount m = load(id);
        AuditValues before = auditOf(m);
        m.setFinancialActivity(activity);
        m.setGlAccount(glAccount(glAccountId));
        FinancialActivityAccount saved = repository.save(m);
        auditLogService.log(AUDIT_TYPE, id.toString(), "UPDATED", before, auditOf(saved));
        return FinancialActivityAccountResponse.from(saved);
    }

    @Transactional
    public void delete(UUID id) {
        repository.delete(load(id));
        auditLogService.log(AUDIT_TYPE, id.toString(), "DELETED");
    }

    private FinancialActivityAccount load(UUID id) {
        return repository.findById(id).orElseThrow(() -> CbaException.notFound("FinancialActivityAccount", id));
    }

    private GlAccount glAccount(UUID id) {
        if (id == null) throw CbaException.badRequest("GL_ACCOUNT_REQUIRED", "glAccountId is required");
        return glAccountRepository.findById(id).orElseThrow(() -> CbaException.notFound("GlAccount", id));
    }

    private static AuditValues auditOf(FinancialActivityAccount m) {
        return AuditValues.of("financialActivity", m.getFinancialActivity(), "glAccountId", m.getGlAccount().getId());
    }
}
