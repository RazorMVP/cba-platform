package com.cba.deposit;


import com.cba.common.time.BankTime;
import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import com.cba.common.reference.ReferenceKind;
import com.cba.common.reference.ReferenceNumbers;
import com.cba.customer.Customer;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RecurringDepositService {

    public record CreateRdProductRequest(
        String name, String shortName, String description, String currencyCode,
        BigDecimal mandatoryRecommendedDepositAmount,
        BigDecimal minDepositAmount, BigDecimal maxDepositAmount, BigDecimal nominalAnnualInterestRate,
        int minDepositTerm, Integer maxDepositTerm, boolean prePenaltyApplicable, BigDecimal prePenaltyInterest
    ) {}

    public record SubmitRdRequest(
        @NotNull UUID customerId, @NotNull UUID productId, @NotNull BigDecimal mandatoryRecommendedDepositAmount,
        int depositPeriod, @NotNull RecurringDepositProduct.TermType depositPeriodType, LocalDate expectedFirstDepositOnDate
    ) {}

    private final RecurringDepositProductRepository productRepository;
    private final RecurringDepositAccountRepository accountRepository;
    private final EntityManager entityManager;
    private final com.cba.accounting.FunctionalCurrency functionalCurrency;
    private final ReferenceNumbers referenceNumbers;
    private final AuditLogService auditLogService;

    @Transactional(readOnly = true)
    public Page<RecurringDepositProduct> listProducts(Pageable p) {
        return productRepository.findAll(p);
    }

    @Transactional(readOnly = true)
    public RecurringDepositProduct getProduct(UUID id) {
        return productRepository.findById(id)
            .orElseThrow(() -> CbaException.notFound("RecurringDepositProduct", id.toString()));
    }

    @Transactional
    public RecurringDepositProduct createProduct(CreateRdProductRequest req) {
        RecurringDepositProduct p = new RecurringDepositProduct();
        mapProduct(p, req);
        return productRepository.save(p);
    }

    @Transactional
    public RecurringDepositProduct updateProduct(UUID id, CreateRdProductRequest req) {
        RecurringDepositProduct p = getProduct(id);
        mapProduct(p, req);
        return productRepository.save(p);
    }

    @Transactional
    public void deleteProduct(UUID id) {
        RecurringDepositProduct p = getProduct(id);
        productRepository.delete(p);
    }

    private void mapProduct(RecurringDepositProduct p, CreateRdProductRequest req) {
        p.setName(req.name());
        p.setShortName(req.shortName());
        p.setDescription(req.description());
        String currency = functionalCurrency.resolve(req.currencyCode(), p.getCurrencyCode());
        com.cba.common.money.CurrencyCodes.requireUnchangedWhenInUse(p.getCurrencyCode(), currency,
                p.getId() != null && accountRepository.existsByProductId(p.getId()), "Recurring deposit product " + p.getName());
        p.setCurrencyCode(currency);
        p.setMandatoryRecommendedDepositAmount(req.mandatoryRecommendedDepositAmount());
        p.setMinDepositAmount(req.minDepositAmount());
        p.setMaxDepositAmount(req.maxDepositAmount());
        p.setNominalAnnualInterestRate(req.nominalAnnualInterestRate());
        p.setMinDepositTerm(req.minDepositTerm());
        p.setMaxDepositTerm(req.maxDepositTerm());
        p.setPrePenaltyApplicable(req.prePenaltyApplicable());
        p.setPrePenaltyInterest(req.prePenaltyInterest());
    }

    @Transactional(readOnly = true)
    public Page<RecurringDepositAccountResponse> listAccounts(UUID customerId, Pageable p) {
        Page<RecurringDepositAccount> page = customerId == null
                ? accountRepository.findAll(p) : accountRepository.findByCustomerId(customerId, p);
        return page.map(RecurringDepositAccountResponse::of);
    }

    @Transactional(readOnly = true)
    public RecurringDepositAccountResponse getAccountResponse(UUID id) {
        return RecurringDepositAccountResponse.of(getAccount(id));
    }

    private RecurringDepositAccount getAccount(UUID id) {
        return accountRepository.findById(id)
            .orElseThrow(() -> CbaException.notFound("RecurringDepositAccount", id.toString()));
    }

    /**
     * A.1, D3a: the customer has completed KYC, the product is active, the instalment is within the product's
     * deposit amounts and the term within its terms.
     */
    @Transactional
    public RecurringDepositAccountResponse submitApplication(SubmitRdRequest req) {
        Customer customer = entityManager.find(Customer.class, req.customerId());
        if (customer == null) throw CbaException.notFound("Customer", req.customerId().toString());
        AccountApplicationRules.requireKycActive(customer);
        RecurringDepositProduct product = getProduct(req.productId());
        AccountApplicationRules.requireProductActive(product.isActive(), "Recurring deposit product " + product.getName());
        AccountApplicationRules.requireAmountWithin(req.mandatoryRecommendedDepositAmount(),
                product.getMinDepositAmount(), product.getMaxDepositAmount(), "mandatoryRecommendedDepositAmount");
        LocalDate today = BankTime.today();
        AccountApplicationRules.requireTermWithin(today, req.depositPeriod(), req.depositPeriodType(),
                product.getMinDepositTerm(), product.getMinDepositTermType(),
                product.getMaxDepositTerm(), product.getMaxDepositTermType());

        RecurringDepositAccount account = new RecurringDepositAccount();
        account.setAccountNumber(referenceNumbers.next(ReferenceKind.RECURRING_DEPOSIT));
        account.setCustomer(customer);
        account.setProduct(product);
        account.setCurrencyCode(product.getCurrencyCode());
        account.setMandatoryRecommendedDepositAmount(req.mandatoryRecommendedDepositAmount());
        account.setDepositPeriod(req.depositPeriod());
        account.setDepositPeriodType(req.depositPeriodType());
        account.setExpectedFirstDepositOnDate(req.expectedFirstDepositOnDate());
        account.setSubmittedOnDate(today);
        account.setNominalAnnualInterestRate(product.getNominalAnnualInterestRate());
        account.setStatus(RecurringDepositAccount.Status.SUBMITTED);
        RecurringDepositAccount saved = accountRepository.save(account);
        auditLogService.log("RecurringDepositAccount", saved.getId().toString(), "SUBMIT", null, auditOf(saved));
        return RecurringDepositAccountResponse.of(saved);
    }

    /** {@code ?command=}: approve | reject decide the application; activate | prematureClose | mature move money (D1a: not built yet). */
    @Transactional
    public RecurringDepositAccountResponse command(UUID id, String command) {
        RecurringDepositAccount account = getAccount(id);
        String name = "recurring deposit " + account.getAccountNumber();
        switch (command) {
            case "approve" -> {
                AccountApplicationRules.requireSubmitted(account.getStatus(), name, command);
                account.setStatus(RecurringDepositAccount.Status.APPROVED);
                account.setApprovedOnDate(BankTime.today());
            }
            case "reject" -> {
                AccountApplicationRules.requireSubmitted(account.getStatus(), name, command);
                account.setStatus(RecurringDepositAccount.Status.REJECTED);
                account.setRejectedOnDate(BankTime.today());
            }
            case "activate", "prematureClose", "mature" -> throw AccountApplicationRules.notBuiltYet(command, name);
            default -> throw AccountApplicationRules.unknownCommand(command, "approve | reject | activate | prematureClose | mature");
        }
        RecurringDepositAccount saved = accountRepository.save(account);
        auditLogService.log("RecurringDepositAccount", id.toString(), command.toUpperCase(), null, auditOf(saved));
        return RecurringDepositAccountResponse.of(saved);
    }

    /** Audit values: facts only, never the entity (audit_log is append-only). */
    private static AuditValues auditOf(RecurringDepositAccount a) {
        return AuditValues.builder()
                .put("accountNumber", a.getAccountNumber())
                .put("customerId", a.getCustomer().getId())
                .put("productId", a.getProduct().getId())
                .put("status", a.getStatus())
                .put("currencyCode", a.getCurrencyCode())
                .put("mandatoryRecommendedDepositAmount", a.getMandatoryRecommendedDepositAmount())
                .put("depositPeriod", a.getDepositPeriod())
                .put("depositPeriodType", a.getDepositPeriodType())
                .put("nominalAnnualInterestRate", a.getNominalAnnualInterestRate())
                .build();
    }
}
