package com.cba.accounting;

import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The chart of accounts (wave 3c PR 1a). Until then the GL accounts screen's Create / Edit / Enable / Disable called
 * endpoints that didn't exist; accounts came only from migrations.
 *
 * <p>Rules (Fineract and Oracle GL apply the same):
 * <ul>
 *   <li>the GL code is unique;</li>
 *   <li>a parent is a header account of the same type, never the account itself or one below it;</li>
 *   <li>an account with journal lines keeps its type and stays a detail account — moving it would reclassify amounts
 *       already reported (IAS 1 §29–30 present classes separately; IAS 8 §41–49 treat a misclassification as a
 *       prior-period error, corrected by journal, not by an edit);</li>
 *   <li>an account with a balance can't be disabled, nor one that a financial activity, a product, a charge, a rule or
 *       a provisioning band points at: postings refuse disabled accounts ({@link GlAccountingService}), so every
 *       posting through it would fail.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class GlAccountService {

    private static final String AUDIT_TYPE = "GL_ACCOUNT";

    /** What a table that points at gl_accounts is, in words, for a refusal. */
    private static final Map<String, String> USED_BY = Map.of(
            "financial_activity_accounts", "a financial activity mapping",
            "loan_products", "a loan product",
            "deposit_products", "a deposit product",
            "charge_definitions", "a charge",
            "accounting_rules", "an accounting rule",
            "provisioning_criteria_definitions", "a provisioning criteria band",
            "tax_components", "a tax component");

    private final GlAccountRepository repository;
    private final JdbcTemplate jdbc;
    private final AuditLogService auditLogService;

    @Transactional(readOnly = true)
    public List<GlAccountResponse> list(boolean includeDisabled, GlAccount.Usage usage) {
        return repository.findAll(Sort.by("glCode")).stream()
                .filter(a -> includeDisabled || !a.isDisabled())
                .filter(a -> usage == null || a.getUsage() == usage)
                .map(GlAccountResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public GlAccountResponse get(UUID id) {
        return GlAccountResponse.from(load(id));
    }

    @Transactional
    public GlAccountResponse create(GlAccountRequest req) {
        GlAccount a = new GlAccount();
        a.setManualEntriesAllowed(req.manualEntriesAllowed() == null || req.manualEntriesAllowed());
        apply(a, req);
        GlAccount saved = repository.save(a);
        auditLogService.log(AUDIT_TYPE, saved.getId().toString(), "CREATED", null, auditOf(saved));
        return GlAccountResponse.from(saved);
    }

    @Transactional
    public GlAccountResponse update(UUID id, GlAccountRequest req) {
        GlAccount a = load(id);
        AuditValues before = auditOf(a);
        GlAccount.Usage usage = req.usage() == null ? GlAccount.Usage.DETAIL : req.usage();
        boolean reclassified = a.getAccountType() != req.accountType() || a.getUsage() != usage;
        if (reclassified && hasPostings(id)) {
            throw CbaException.conflict("GL_ACCOUNT_HAS_POSTINGS", "GL account " + a.getGlCode()
                    + " has journal lines: its type and usage can't change (that would reclassify amounts already "
                    + "reported). Open a new account and move the balance by journal.");
        }
        if (reclassified && hasChildren(id)) {
            throw CbaException.conflict("GL_ACCOUNT_HAS_CHILDREN", "GL account " + a.getGlCode()
                    + " is the parent of other accounts: move them first, then change its type or usage");
        }
        if (req.manualEntriesAllowed() != null) a.setManualEntriesAllowed(req.manualEntriesAllowed());
        apply(a, req);
        GlAccount saved = repository.save(a);
        auditLogService.log(AUDIT_TYPE, id.toString(), "UPDATED", before, auditOf(saved));
        return GlAccountResponse.from(saved);
    }

    /** {@code POST /glaccounts/{id}?command=enable|disable}. */
    @Transactional
    public GlAccountResponse command(UUID id, String command) {
        GlAccount a = load(id);
        switch (command == null ? "" : command) {
            case "disable" -> {
                requireNoBalance(a);
                requireNotReferenced(a);
                a.setDisabled(true);
            }
            case "enable" -> a.setDisabled(false);
            default -> throw CbaException.badRequest("UNKNOWN_COMMAND",
                    "Unknown command '" + command + "': use enable or disable");
        }
        GlAccount saved = repository.save(a);
        auditLogService.log(AUDIT_TYPE, id.toString(), saved.isDisabled() ? "DISABLED" : "ENABLED");
        return GlAccountResponse.from(saved);
    }

    // ── rules ─────────────────────────────────────────────────────────────────

    private void apply(GlAccount a, GlAccountRequest req) {
        String code = req.glCode().trim();
        repository.findByGlCode(code).filter(other -> !other.getId().equals(a.getId())).ifPresent(other -> {
            throw CbaException.conflict("GL_CODE_EXISTS", "GL code " + code + " is already used by " + other.getName());
        });
        GlAccount parent = req.parentId() == null ? null : parent(a, req);
        a.setGlCode(code);
        a.setName(req.name().trim());
        a.setAccountType(req.accountType());
        a.setUsage(req.usage() == null ? GlAccount.Usage.DETAIL : req.usage());
        a.setDescription(req.description() == null || req.description().isBlank() ? null : req.description().trim());
        a.setParent(parent);
    }

    private GlAccount parent(GlAccount a, GlAccountRequest req) {
        GlAccount parent = repository.findById(req.parentId()).orElseThrow(() ->
                CbaException.badRequest("INVALID_PARENT", "Parent GL account " + req.parentId() + " doesn't exist"));
        if (parent.getUsage() != GlAccount.Usage.HEADER || parent.getAccountType() != req.accountType()) {
            throw CbaException.badRequest("INVALID_PARENT", "The parent must be a header account of type "
                    + req.accountType() + "; " + parent.getGlCode() + " is a " + parent.getUsage() + " "
                    + parent.getAccountType() + " account");
        }
        for (GlAccount up = parent; up != null; up = up.getParent()) {
            if (a.getId() != null && a.getId().equals(up.getId())) {
                throw CbaException.badRequest("INVALID_PARENT",
                        "A GL account can't sit under itself or under an account below it");
            }
        }
        return parent;
    }

    private void requireNoBalance(GlAccount a) {
        List<Map<String, Object>> open = jdbc.queryForList(
                "SELECT currency_code, SUM(CASE entry_type WHEN 'DEBIT' THEN amount ELSE -amount END) AS balance "
                + "FROM journal_entries WHERE gl_account_id = ? GROUP BY currency_code "
                + "HAVING SUM(CASE entry_type WHEN 'DEBIT' THEN amount ELSE -amount END) <> 0 ORDER BY currency_code",
                a.getId());
        if (!open.isEmpty()) {
            List<String> balances = new ArrayList<>();
            open.forEach(r -> balances.add(r.get("currency_code") + " " + ((BigDecimal) r.get("balance")).toPlainString()));
            throw CbaException.conflict("GL_ACCOUNT_HAS_BALANCE", "GL account " + a.getGlCode() + " has a balance ("
                    + String.join(", ", balances) + "): move it to another account by journal before disabling it");
        }
    }

    /**
     * Every column with a foreign key to gl_accounts, read from the catalogue so a new link counts without a change
     * here — except journal lines (the balance rule covers them) and the account tree itself.
     */
    private void requireNotReferenced(GlAccount a) {
        List<Map<String, Object>> links = jdbc.queryForList(
                "SELECT kcu.table_name, kcu.column_name "
                + "FROM information_schema.referential_constraints rc "
                + "JOIN information_schema.key_column_usage kcu "
                + "  ON kcu.constraint_name = rc.constraint_name AND kcu.constraint_schema = rc.constraint_schema "
                + "JOIN information_schema.constraint_column_usage ccu "
                + "  ON ccu.constraint_name = rc.unique_constraint_name AND ccu.constraint_schema = rc.unique_constraint_schema "
                + "WHERE ccu.table_name = 'gl_accounts' AND kcu.table_schema = current_schema() "
                + "ORDER BY kcu.table_name, kcu.column_name");
        for (Map<String, Object> link : links) {
            String table = (String) link.get("table_name");
            String column = (String) link.get("column_name");
            if (table.equals("journal_entries") || table.equals("gl_accounts")) continue;
            // Identifiers come from the catalogue, not from a request; quoted all the same.
            Boolean used = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM \"" + table.replace("\"", "")
                    + "\" WHERE \"" + column.replace("\"", "") + "\" = ?)", Boolean.class, a.getId());
            if (Boolean.TRUE.equals(used)) {
                throw CbaException.conflict("GL_ACCOUNT_IN_USE", "GL account " + a.getGlCode() + " is used by "
                        + USED_BY.getOrDefault(table, table) + " (" + table + "." + column
                        + "): postings refuse a disabled account, so point that at another account first");
            }
        }
    }

    private boolean hasPostings(UUID id) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM journal_entries WHERE gl_account_id = ?)", Boolean.class, id));
    }

    private boolean hasChildren(UUID id) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM gl_accounts WHERE parent_id = ?)", Boolean.class, id));
    }

    private GlAccount load(UUID id) {
        return repository.findById(id).orElseThrow(() -> CbaException.notFound("GlAccount", id));
    }

    private static AuditValues auditOf(GlAccount a) {
        return AuditValues.builder()
                .put("glCode", a.getGlCode())
                .put("name", a.getName())
                .put("accountType", a.getAccountType())
                .put("usage", a.getUsage())
                .put("parentId", a.getParent() == null ? null : a.getParent().getId())
                .put("manualEntriesAllowed", a.isManualEntriesAllowed())
                .put("disabled", a.isDisabled())
                .build();
    }
}
