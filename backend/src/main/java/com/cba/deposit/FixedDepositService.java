package com.cba.deposit;


import com.cba.common.time.BankTime;
import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class FixedDepositService {

    public record CreateFdProductRequest(
        String name, String shortName, String description, String currencyCode,
        BigDecimal minDepositAmount, BigDecimal maxDepositAmount, BigDecimal nominalAnnualInterestRate,
        int minDepositTerm, Integer maxDepositTerm, boolean prePenaltyApplicable, BigDecimal prePenaltyInterest
    ) {}


    private final FixedDepositProductRepository productRepository;
    private final FixedDepositAccountRepository accountRepository;
    private final com.cba.accounting.FunctionalCurrency functionalCurrency;
    private final AuditLogService auditLogService;

    @Transactional(readOnly = true)
    public Page<FixedDepositProduct> listProducts(Pageable p) {
        return productRepository.findAll(p);
    }

    @Transactional(readOnly = true)
    public FixedDepositProduct getProduct(UUID id) {
        return productRepository.findById(id)
            .orElseThrow(() -> CbaException.notFound("FixedDepositProduct", id.toString()));
    }

    @Transactional
    public FixedDepositProduct createProduct(CreateFdProductRequest req) {
        FixedDepositProduct p = new FixedDepositProduct();
        mapProduct(p, req);
        return productRepository.save(p);
    }

    @Transactional
    public FixedDepositProduct updateProduct(UUID id, CreateFdProductRequest req) {
        FixedDepositProduct p = getProduct(id);
        mapProduct(p, req);
        return productRepository.save(p);
    }

    @Transactional
    public void deleteProduct(UUID id) {
        FixedDepositProduct p = getProduct(id);
        productRepository.delete(p);
    }

    private void mapProduct(FixedDepositProduct p, CreateFdProductRequest req) {
        p.setName(req.name());
        p.setShortName(req.shortName());
        p.setDescription(req.description());
        String currency = functionalCurrency.resolve(req.currencyCode(), p.getCurrencyCode());
        com.cba.common.money.CurrencyCodes.requireUnchangedWhenInUse(p.getCurrencyCode(), currency,
                p.getId() != null && accountRepository.existsByProductId(p.getId()), "Fixed deposit product " + p.getName());
        p.setCurrencyCode(currency);
        p.setMinDepositAmount(req.minDepositAmount());
        p.setMaxDepositAmount(req.maxDepositAmount());
        p.setNominalAnnualInterestRate(req.nominalAnnualInterestRate());
        p.setMinDepositTerm(req.minDepositTerm());
        p.setMaxDepositTerm(req.maxDepositTerm());
        p.setPrePenaltyApplicable(req.prePenaltyApplicable());
        p.setPrePenaltyInterest(req.prePenaltyInterest());
    }

    @Transactional(readOnly = true)
    public Page<FixedDepositAccountResponse> listAccounts(UUID customerId, Pageable p) {
        Page<FixedDepositAccount> page = customerId == null
                ? accountRepository.findAll(p) : accountRepository.findByCustomerId(customerId, p);
        return page.map(FixedDepositAccountResponse::of);
    }

    @Transactional(readOnly = true)
    public FixedDepositAccountResponse getAccountResponse(UUID id) {
        return FixedDepositAccountResponse.of(getAccount(id));
    }

    private FixedDepositAccount getAccount(UUID id) {
        return accountRepository.findById(id)
            .orElseThrow(() -> CbaException.notFound("FixedDepositAccount", id.toString()));
    }

    /** {@code ?command=}: approve | reject decide the application; activate | prematureClose | mature move money (D1a: not built yet). */
    @Transactional
    public FixedDepositAccountResponse command(UUID id, String command) {
        FixedDepositAccount account = getAccount(id);
        String name = "fixed deposit " + account.getAccountNumber();
        switch (command) {
            case "approve" -> {
                AccountApplicationRules.requireSubmitted(account.getStatus(), name, command);
                account.setStatus(FixedDepositAccount.Status.APPROVED);
                account.setApprovedOnDate(BankTime.today());
            }
            case "reject" -> {
                AccountApplicationRules.requireSubmitted(account.getStatus(), name, command);
                account.setStatus(FixedDepositAccount.Status.REJECTED);
                account.setRejectedOnDate(BankTime.today());
            }
            case "activate", "prematureClose", "mature" -> throw AccountApplicationRules.notBuiltYet(command, name);
            default -> throw AccountApplicationRules.unknownCommand(command, "approve | reject | activate | prematureClose | mature");
        }
        FixedDepositAccount saved = accountRepository.save(account);
        auditLogService.log("FixedDepositAccount", id.toString(), command.toUpperCase(), null, auditOf(saved));
        return FixedDepositAccountResponse.of(saved);
    }

    /** Audit values: facts only, never the entity (audit_log is append-only). */
    private static AuditValues auditOf(FixedDepositAccount a) {
        return AuditValues.builder()
                .put("accountNumber", a.getAccountNumber())
                .put("customerId", a.getCustomer().getId())
                .put("productId", a.getProduct().getId())
                .put("status", a.getStatus())
                .put("currencyCode", a.getCurrencyCode())
                .put("depositAmount", a.getDepositAmount())
                .put("depositPeriod", a.getDepositPeriod())
                .put("depositPeriodType", a.getDepositPeriodType())
                .put("nominalAnnualInterestRate", a.getNominalAnnualInterestRate())
                .build();
    }
}
