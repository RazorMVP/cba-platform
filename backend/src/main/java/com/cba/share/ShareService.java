package com.cba.share;


import com.cba.common.time.BankTime;
import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import com.cba.common.reference.ReferenceKind;
import com.cba.common.reference.ReferenceNumbers;
import com.cba.deposit.AccountApplicationRules;
import com.cba.customer.Customer;
import jakarta.persistence.EntityManager;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ShareService {

    public record CreateShareProductRequest(
        String name, String shortName, String description, String currencyCode,
        Long totalShares, BigDecimal unitPrice, Long nominalShares,
        Long minimumShares, Long maximumShares,
        Integer minimumActivePeriodFrequency, String minimumActivePeriodFrequencyType,
        Integer lockInPeriodFrequency, String lockInPeriodFrequencyType,
        boolean allowDividendsForInactive
    ) {}

    public record ApplySharesRequest(
        @NotNull UUID customerId, @NotNull UUID productId, @NotNull Long requestedShares
    ) {}

    public record ShareTransactionRequest(
        Long numberOfShares, BigDecimal unitPrice, LocalDate transactionDate
    ) {}

    private final ShareProductRepository productRepository;
    private final ShareAccountRepository accountRepository;
    private final ShareAccountTransactionRepository transactionRepository;
    private final EntityManager entityManager;
    private final AuditLogService auditLogService;
    private final com.cba.accounting.FunctionalCurrency functionalCurrency;
    private final ReferenceNumbers referenceNumbers;

    // ── Share Products ────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Page<ShareProduct> listProducts(Pageable p) {
        return productRepository.findAll(p);
    }

    @Transactional(readOnly = true)
    public ShareProduct getProduct(UUID id) {
        return productRepository.findById(id)
            .orElseThrow(() -> CbaException.notFound("ShareProduct", id.toString()));
    }

    @Transactional
    public ShareProduct createProduct(CreateShareProductRequest req) {
        if (productRepository.existsByShortName(req.shortName())) {
            throw CbaException.conflict("SHORT_NAME_EXISTS", "Short name '" + req.shortName() + "' already exists");
        }
        ShareProduct p = new ShareProduct();
        mapProduct(p, req);
        ShareProduct saved = productRepository.save(p);
        auditLogService.log("ShareProduct", saved.getId().toString(), "CREATE", null, auditOf(saved));
        return saved;
    }

    @Transactional
    public ShareProduct updateProduct(UUID id, CreateShareProductRequest req) {
        ShareProduct p = getProduct(id);
        if (!p.getShortName().equals(req.shortName()) && productRepository.existsByShortName(req.shortName())) {
            throw CbaException.conflict("SHORT_NAME_EXISTS", "Short name '" + req.shortName() + "' already exists");
        }
        mapProduct(p, req);
        ShareProduct saved = productRepository.save(p);
        auditLogService.log("ShareProduct", id.toString(), "UPDATE", null, auditOf(saved));
        return saved;
    }

    @Transactional
    public void deleteProduct(UUID id) {
        ShareProduct p = getProduct(id);
        productRepository.delete(p);
        auditLogService.log("ShareProduct", id.toString(), "DELETE");
    }

    // ── Share Accounts ────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Page<ShareAccountResponse> listAccounts(UUID customerId, Pageable p) {
        Page<ShareAccount> page = customerId == null
                ? accountRepository.findAll(p) : accountRepository.findByCustomerId(customerId, p);
        return page.map(ShareAccountResponse::of);
    }

    @Transactional(readOnly = true)
    public ShareAccountResponse getAccountResponse(UUID id) {
        return ShareAccountResponse.of(getAccount(id));
    }

    private ShareAccount getAccount(UUID id) {
        return accountRepository.findById(id)
            .orElseThrow(() -> CbaException.notFound("ShareAccount", id.toString()));
    }

    /**
     * A.1, D3a: the customer has completed KYC, the product is active, and the shares asked for are within the
     * product's minimum and maximum and no more than it has left to issue.
     */
    @Transactional
    public ShareAccountResponse applyForShares(ApplySharesRequest req) {
        Customer customer = entityManager.find(Customer.class, req.customerId());
        if (customer == null) throw CbaException.notFound("Customer", req.customerId().toString());
        AccountApplicationRules.requireKycActive(customer);
        ShareProduct product = getProduct(req.productId());
        AccountApplicationRules.requireProductActive(product.isActive(), "Share product " + product.getName());
        requireSharesWithin(req.requestedShares(), product);

        ShareAccount account = new ShareAccount();
        account.setAccountNumber(referenceNumbers.next(ReferenceKind.SHARE_ACCOUNT));
        account.setCustomer(customer);
        account.setProduct(product);
        account.setCurrencyCode(product.getCurrencyCode());
        account.setRequestedShares(req.requestedShares());
        account.setUnitPrice(product.getUnitPrice());
        account.setSubmittedOnDate(BankTime.today());
        account.setStatus(ShareAccount.Status.SUBMITTED);
        ShareAccount saved = accountRepository.save(account);
        auditLogService.log("ShareAccount", saved.getId().toString(), "SUBMIT", null, auditOf(saved));
        return ShareAccountResponse.of(saved);
    }

    static void requireSharesWithin(Long requested, ShareProduct product) {
        if (requested == null || requested <= 0) {
            throw CbaException.badRequest("SHARES_OUT_OF_RANGE", "requestedShares must be greater than zero");
        }
        if (product.getMinimumShares() != null && requested < product.getMinimumShares()) {
            throw CbaException.badRequest("SHARES_OUT_OF_RANGE",
                    "requestedShares is below the product's minimum of " + product.getMinimumShares());
        }
        if (product.getMaximumShares() != null && requested > product.getMaximumShares()) {
            throw CbaException.badRequest("SHARES_OUT_OF_RANGE",
                    "requestedShares is above the product's maximum of " + product.getMaximumShares());
        }
        if (product.getTotalShares() != null) {
            long left = product.getTotalShares() - (product.getSharesIssued() == null ? 0 : product.getSharesIssued());
            if (requested > left) {
                throw CbaException.badRequest("SHARES_OUT_OF_RANGE",
                        "requestedShares is more than the " + left + " shares the product has left to issue");
            }
        }
    }

    /**
     * {@code ?command=}: approve | reject decide the application; activate (issues the shares against their
     * price) and close (pays their value out) move money — D1a: not built yet.
     */
    @Transactional
    public ShareAccountResponse command(UUID id, String command) {
        ShareAccount account = getAccount(id);
        String name = "share account " + account.getAccountNumber();
        switch (command) {
            case "approve" -> {
                AccountApplicationRules.requireSubmitted(account.getStatus(), name, command);
                account.setStatus(ShareAccount.Status.APPROVED);
                account.setApprovedShares(account.getRequestedShares());
                account.setApprovedOnDate(BankTime.today());
            }
            case "reject" -> {
                AccountApplicationRules.requireSubmitted(account.getStatus(), name, command);
                account.setStatus(ShareAccount.Status.REJECTED);
                account.setRejectedOnDate(BankTime.today());
            }
            case "activate", "close" -> throw AccountApplicationRules.notBuiltYet(command, name);
            default -> throw AccountApplicationRules.unknownCommand(command, "approve | reject | activate | close");
        }
        ShareAccount saved = accountRepository.save(account);
        auditLogService.log("ShareAccount", id.toString(), command.toUpperCase(), null, auditOf(saved));
        return ShareAccountResponse.of(saved);
    }

    // ── Share Transactions ────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Page<ShareTransactionResponse> getTransactions(UUID accountId, Pageable p) {
        getAccount(accountId);
        return transactionRepository.findByShareAccountId(accountId, p).map(ShareTransactionResponse::of);
    }

    /** Purchase and redeem move money for the shares' price — D1a: not built yet (GL posting PR 3). */
    @Transactional(readOnly = true)
    public ShareTransactionResponse transaction(UUID accountId, String type) {
        ShareAccount account = getAccount(accountId);
        String name = "share account " + account.getAccountNumber();
        if ("purchase".equals(type) || "redeem".equals(type)) {
            throw AccountApplicationRules.notBuiltYet(type, name);
        }
        throw CbaException.badRequest("UNKNOWN_TRANSACTION_TYPE", "Unknown transaction type: " + type + " (purchase | redeem)");
    }

    // ── Helpers ───────────────────────────────────────────────────────

    private void mapProduct(ShareProduct p, CreateShareProductRequest req) {
        p.setName(req.name());
        p.setShortName(req.shortName());
        p.setDescription(req.description());
        String currency = functionalCurrency.resolve(req.currencyCode(), p.getCurrencyCode());
        com.cba.common.money.CurrencyCodes.requireUnchangedWhenInUse(p.getCurrencyCode(), currency,
                p.getId() != null && accountRepository.existsByProductId(p.getId()), "Share product " + p.getName());
        p.setCurrencyCode(currency);
        p.setTotalShares(req.totalShares());
        p.setUnitPrice(req.unitPrice());
        p.setNominalShares(req.nominalShares());
        p.setMinimumShares(req.minimumShares());
        p.setMaximumShares(req.maximumShares());
        p.setMinimumActivePeriodFrequency(req.minimumActivePeriodFrequency());
        p.setMinimumActivePeriodFrequencyType(req.minimumActivePeriodFrequencyType());
        p.setLockInPeriodFrequency(req.lockInPeriodFrequency());
        p.setLockInPeriodFrequencyType(req.lockInPeriodFrequencyType());
        p.setAllowDividendsForInactive(req.allowDividendsForInactive());
    }

    // ── Audit values: facts only, never the entity (audit_log is append-only) ──

    private static AuditValues auditOf(ShareAccount e) {
        return AuditValues.builder()
                .put("accountNumber", e.getAccountNumber())
                .put("customerId", e.getCustomer() == null ? null : e.getCustomer().getId())
                .put("productId", e.getProduct() == null ? null : e.getProduct().getId())
                .put("status", e.getStatus())
                .put("requestedShares", e.getRequestedShares())
                .put("approvedShares", e.getApprovedShares())
                .put("totalSharesHeld", e.getTotalSharesHeld())
                .put("unitPrice", e.getUnitPrice())
                .put("submittedOnDate", e.getSubmittedOnDate())
                .put("approvedOnDate", e.getApprovedOnDate())
                .put("rejectedOnDate", e.getRejectedOnDate())
                .put("activatedOnDate", e.getActivatedOnDate())
                .put("closedOnDate", e.getClosedOnDate())
                .build();
    }

    private static AuditValues auditOf(ShareProduct e) {
        return AuditValues.builder()
                .put("name", e.getName())
                .put("shortName", e.getShortName())
                .put("description", e.getDescription())
                .put("currencyCode", e.getCurrencyCode())
                .put("totalShares", e.getTotalShares())
                .put("sharesIssued", e.getSharesIssued())
                .put("unitPrice", e.getUnitPrice())
                .put("nominalShares", e.getNominalShares())
                .put("minimumShares", e.getMinimumShares())
                .put("maximumShares", e.getMaximumShares())
                .put("minimumActivePeriodFrequency", e.getMinimumActivePeriodFrequency())
                .put("minimumActivePeriodFrequencyType", e.getMinimumActivePeriodFrequencyType())
                .put("lockInPeriodFrequency", e.getLockInPeriodFrequency())
                .put("lockInPeriodFrequencyType", e.getLockInPeriodFrequencyType())
                .put("allowDividendsForInactive", e.isAllowDividendsForInactive())
                .put("active", e.isActive())
                .build();
    }
}
