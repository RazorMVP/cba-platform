package com.cba.social;

import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.AuditorAware;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Four-eyes approval: one user makes a request, a different user approves or rejects it.
 *
 * <p>Both identities are the signed-in user (the {@link AuditorAware} value, the same identity
 * reports and external payments compare for {@code 403 SAME_USER}) — never a value from the
 * request. Until cont. 101 the maker came from the request body and the checker from an optional
 * parameter, so anyone could approve their own request by naming someone else.
 *
 * <p>Approving records the decision; it does not execute the command.
 */
@Service
@RequiredArgsConstructor
public class MakerCheckerService {

    /** The maker is whoever is signed in; a {@code madeByUserId} sent by older clients is ignored. */
    public record CreateMakerCheckerRequest(
        @NotBlank @Size(max = 100) String actionName,
        @NotBlank @Size(max = 100) String entityName,
        UUID entityId,
        @NotBlank String commandAsJson
    ) {}

    /** V72 marks makers and checkers recorded before identities were verified. */
    static final String UNVERIFIED_PREFIX = "unverified:";

    private final MakerCheckerRepository makerCheckerRepository;
    private final AuditLogService auditLogService;
    private final AuditorAware<String> auditorAware;
    private final ObjectMapper objectMapper;

    /** Newest first; all statuses when {@code status} is null. */
    @Transactional(readOnly = true)
    public Page<MakerChecker> list(MakerChecker.Status status, Pageable p) {
        Pageable newestFirst = PageRequest.of(p.getPageNumber(), p.getPageSize(),
                p.getSort().isSorted() ? p.getSort() : Sort.by(Sort.Direction.DESC, "madeOnDate"));
        return status == null
                ? makerCheckerRepository.findAll(newestFirst)
                : makerCheckerRepository.findByStatus(status, newestFirst);
    }

    @Transactional(readOnly = true)
    public MakerChecker get(UUID id) {
        return makerCheckerRepository.findById(id)
            .orElseThrow(() -> CbaException.notFound("MakerChecker", id));
    }

    @Transactional
    public MakerChecker create(CreateMakerCheckerRequest req) {
        requireJsonObject(req.commandAsJson());
        MakerChecker mc = new MakerChecker();
        mc.setActionName(req.actionName());
        mc.setEntityName(req.entityName());
        mc.setEntityId(req.entityId());
        mc.setCommandAsJson(req.commandAsJson());
        mc.setMadeBy(currentUser());
        MakerChecker saved = makerCheckerRepository.save(mc);
        auditLogService.log("MakerChecker", saved.getId().toString(), "MAKE", null, auditOf(saved));
        return saved;
    }

    @Transactional
    public MakerChecker approve(UUID id) {
        return decide(id, MakerChecker.Status.APPROVED, "APPROVE");
    }

    @Transactional
    public MakerChecker reject(UUID id) {
        return decide(id, MakerChecker.Status.REJECTED, "REJECT");
    }

    /**
     * A concurrent decision on the same entry loses on {@code @Version} at commit and is answered
     * {@code 409 CONCURRENT_UPDATE} by the exception handler.
     */
    private MakerChecker decide(UUID id, MakerChecker.Status outcome, String action) {
        MakerChecker mc = get(id);
        if (mc.getStatus() != MakerChecker.Status.PENDING)
            throw CbaException.badRequest("NOT_PENDING", "Entry is not in PENDING state");
        if (mc.getMadeBy().startsWith(UNVERIFIED_PREFIX)) {
            // Made before V72: the maker is a client-supplied id, so SAME_USER can't be checked — the
            // real maker could approve it. Withdraw it and submit it again under a verified identity.
            throw CbaException.forbidden("UNVERIFIED_MAKER",
                    "This request was made before makers were verified; withdraw it and submit it again");
        }
        String checker = currentUser();
        if (checker.equals(mc.getMadeBy())) {
            throw CbaException.forbidden("SAME_USER",
                    "A request must be approved or rejected by a different user from the one who made it");
        }
        mc.setStatus(outcome);
        mc.setCheckedBy(checker);
        mc.setCheckedOnDate(OffsetDateTime.now());
        mc.setProcessingResult(outcome.name());
        MakerChecker saved = makerCheckerRepository.save(mc);
        auditLogService.log("MakerChecker", id.toString(), action, null, auditOf(saved));
        return saved;
    }

    /** A pending request can be withdrawn by the user who made it, or by an administrator. */
    @Transactional
    public void delete(UUID id) {
        MakerChecker mc = get(id);
        if (mc.getStatus() != MakerChecker.Status.PENDING)
            throw CbaException.badRequest("NOT_PENDING", "Only PENDING entries can be deleted");
        if (!currentUser().equals(mc.getMadeBy()) && !isAdmin()) {
            throw CbaException.forbidden("NOT_MAKER",
                    "Only the user who made the request, or an administrator, can withdraw it");
        }
        makerCheckerRepository.delete(mc);
        auditLogService.log("MakerChecker", id.toString(), "DELETE");
    }

    private String currentUser() {
        return auditorAware.getCurrentAuditor()
                .filter(u -> !u.isBlank())
                .orElseThrow(() -> CbaException.forbidden("USER_UNIDENTIFIED", "The signed-in user could not be identified"));
    }

    private static boolean isAdmin() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority).anyMatch("ROLE_ADMIN"::equals);
    }

    private void requireJsonObject(String json) {
        JsonNode node;
        try {
            node = objectMapper.readTree(json);
        } catch (JsonProcessingException e) {
            node = null;
        }
        if (node == null || !node.isObject()) {
            throw CbaException.badRequest("INVALID_COMMAND_JSON", "commandAsJson must be a JSON object");
        }
    }

    /** The command itself ({@code commandAsJson}) can hold any request, personal data included: never recorded. */
    private static AuditValues auditOf(MakerChecker mc) {
        return AuditValues.of("actionName", mc.getActionName(), "entityName", mc.getEntityName(),
                "entityId", mc.getEntityId(), "status", mc.getStatus(),
                "madeBy", mc.getMadeBy(), "checkedBy", mc.getCheckedBy());
    }
}
