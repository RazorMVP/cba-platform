package com.cba.charge;

import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import com.cba.common.time.BankTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Loan-fee cap rules (L.4, plan {@code docs/plans/2026-12-23-l4-configurable-fee-caps.md}). Rules are dated: a
 * revision of the regulator's guide is a new rule from its start date and the old one ended, so what a loan's fees
 * were checked against stays readable. A rule in force or past keeps its numbers (L4-6).
 */
@Service
@RequiredArgsConstructor
public class ChargeCapService {

    private final ChargeCapRepository repository;
    private final AuditLogService auditLogService;

    /** Every rule, or only those in force on {@code date}. */
    @Transactional(readOnly = true)
    public List<ChargeCapResponse> list(LocalDate date) {
        LocalDate today = BankTime.today();
        return repository.findAllByOrderByCategoryAscEffectiveFromDesc().stream()
                .filter(c -> date == null || c.inForceOn(date))
                .map(c -> ChargeCapResponse.of(c, today))
                .toList();
    }

    @Transactional(readOnly = true)
    public ChargeCapResponse get(UUID id) {
        return ChargeCapResponse.of(cap(id), BankTime.today());
    }

    /** The rule of {@code category} for a loan of {@code scope} in force on {@code date}, if any. */
    @Transactional(readOnly = true)
    public Optional<ChargeCap> inForce(RegulatoryCategory category, ChargeCap.CurrencyScope scope, LocalDate date) {
        return repository.findByCategory(category).stream()
                .filter(c -> c.appliesTo(scope) && c.inForceOn(date))
                .findFirst();
    }

    @Transactional
    public ChargeCapResponse create(ChargeCapRequest request) {
        LocalDate today = BankTime.today();
        requireValid(request);
        if (request.effectiveFrom().isBefore(today)) {
            throw CbaException.badRequest("INVALID_DATES",
                    "A new rule starts today at the earliest: charges already accepted were checked without it");
        }
        requireNoOverlap(null, request.category(), request.currencyScope(), request.effectiveFrom(),
                request.effectiveTo());
        ChargeCap cap = new ChargeCap();
        apply(cap, request);
        ChargeCap saved = repository.saveAndFlush(cap);
        auditLogService.log("CHARGE_CAP", saved.getId().toString(), "CREATED", (AuditValues) null, auditOf(saved));
        return ChargeCapResponse.of(saved, today);
    }

    @Transactional
    public ChargeCapResponse update(UUID id, ChargeCapRequest request) {
        LocalDate today = BankTime.today();
        ChargeCap cap = cap(id);
        requireValid(request);
        boolean started = !cap.getEffectiveFrom().isAfter(today);
        if (started) {
            boolean numbersChanged = cap.getCategory() != request.category()
                    || cap.getCurrencyScope() != request.currencyScope()
                    || cap.getMaxPercent().compareTo(request.maxPercent()) != 0
                    || !Objects.equals(cap.getGraceDays(), graceDays(request))
                    || !cap.getEffectiveFrom().equals(request.effectiveFrom())
                    || !cap.getSource().equals(request.source().trim());
            if (numbersChanged) {
                throw CbaException.conflict("CHARGE_CAP_IN_FORCE", "This rule has been in force since "
                        + cap.getEffectiveFrom() + ": only its end date can change. End it and add the next rule");
            }
            boolean endChanged = !Objects.equals(cap.getEffectiveTo(), request.effectiveTo());
            if (endChanged && cap.getEffectiveTo() != null && cap.getEffectiveTo().isBefore(today)) {
                throw CbaException.conflict("CHARGE_CAP_IN_FORCE",
                        "This rule ended on " + cap.getEffectiveTo() + ": a past rule can't change");
            }
            if (endChanged && request.effectiveTo() != null && request.effectiveTo().isBefore(today)) {
                throw CbaException.conflict("CHARGE_CAP_IN_FORCE", "This rule is in force: it can end today at the earliest");
            }
        } else if (request.effectiveFrom().isBefore(today)) {
            throw CbaException.badRequest("INVALID_DATES", "A rule starts today at the earliest");
        }
        requireNoOverlap(id, request.category(), request.currencyScope(), request.effectiveFrom(), request.effectiveTo());
        AuditValues before = auditOf(cap);
        apply(cap, request);
        ChargeCap saved = repository.saveAndFlush(cap);
        auditLogService.log("CHARGE_CAP", id.toString(), "UPDATED", before, auditOf(saved));
        return ChargeCapResponse.of(saved, today);
    }

    /** Only a rule not yet in force can be deleted; one in force or past is ended instead. */
    @Transactional
    public void delete(UUID id) {
        ChargeCap cap = cap(id);
        if (!cap.getEffectiveFrom().isAfter(BankTime.today())) {
            throw CbaException.conflict("CHARGE_CAP_IN_FORCE", "This rule has been in force since "
                    + cap.getEffectiveFrom() + ": it can't be deleted. Give it an end date instead");
        }
        AuditValues before = auditOf(cap);
        repository.delete(cap);
        auditLogService.log("CHARGE_CAP", id.toString(), "DELETED", before, (AuditValues) null);
    }

    // ── Rules ────────────────────────────────────────────────────────────────────────────────────────────────────

    private static void requireValid(ChargeCapRequest request) {
        if (request.effectiveTo() != null && request.effectiveTo().isBefore(request.effectiveFrom())) {
            throw CbaException.badRequest("INVALID_DATES", "effectiveTo can't be before effectiveFrom");
        }
        if (request.graceDays() != null && request.category() != RegulatoryCategory.PENAL_CHARGE) {
            throw CbaException.badRequest("GRACE_DAYS_ONLY_FOR_PENAL_CHARGE",
                    "Grace days apply to penal charges only, not " + request.category());
        }
    }

    private void requireNoOverlap(UUID self, RegulatoryCategory category, ChargeCap.CurrencyScope scope,
                                  LocalDate from, LocalDate to) {
        for (ChargeCap other : repository.findByCategory(category)) {
            if (!other.getId().equals(self) && ChargeCap.scopesOverlap(other.getCurrencyScope(), scope)
                    && other.overlaps(from, to)) {
                throw CbaException.badRequest("OVERLAPPING_CAPS", "A " + category + " rule for " + other.getCurrencyScope()
                        + " loans is in force on some of the same days (from " + other.getEffectiveFrom()
                        + (other.getEffectiveTo() == null ? ", no end" : " to " + other.getEffectiveTo())
                        + "): give it an end date first");
            }
        }
    }

    private static Integer graceDays(ChargeCapRequest request) {
        if (request.category() != RegulatoryCategory.PENAL_CHARGE) return null;
        return request.graceDays() == null ? Integer.valueOf(0) : request.graceDays();
    }

    private static void apply(ChargeCap cap, ChargeCapRequest request) {
        cap.setCategory(request.category());
        cap.setCurrencyScope(request.currencyScope());
        cap.setMaxPercent(request.maxPercent());
        cap.setGraceDays(graceDays(request));
        cap.setEffectiveFrom(request.effectiveFrom());
        cap.setEffectiveTo(request.effectiveTo());
        cap.setSource(request.source().trim());
    }

    private ChargeCap cap(UUID id) {
        return repository.findById(id).orElseThrow(() -> CbaException.notFound("ChargeCap", id.toString()));
    }

    private static AuditValues auditOf(ChargeCap c) {
        return AuditValues.of("category", c.getCategory(), "currencyScope", c.getCurrencyScope(),
                "maxPercent", c.getMaxPercent(), "graceDays", c.getGraceDays(), "effectiveFrom", c.getEffectiveFrom(),
                "effectiveTo", c.getEffectiveTo(), "source", c.getSource());
    }
}
