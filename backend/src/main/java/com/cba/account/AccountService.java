package com.cba.account;


import com.cba.common.time.BankTime;
import com.cba.common.reference.ReferenceKind;
import com.cba.common.reference.ReferenceNumbers;
import com.cba.account.algorithm.AccountNumberAlgorithmService;
import com.cba.account.dto.CardFunds;
import com.cba.account.dto.CardHoldRequest;
import com.cba.account.dto.CardHoldResult;
import com.cba.account.dto.*;
import com.cba.account.term.DepositAccountTerm;
import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import com.cba.customer.Customer;
import com.cba.customer.CustomerRepository;
import com.cba.customer.KycStatus;
import com.cba.notification.AccountEvent;
import com.cba.product.DepositProduct;
import com.cba.product.DepositProductRepository;
import com.cba.system.GlobalConfigurationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class AccountService {

    private final AccountRepository accountRepository;
    private final ReferenceNumbers referenceNumbers;
    private final TransactionRepository transactionRepository;
    private final CustomerRepository customerRepository;
    private final DepositProductRepository depositProductRepository;
    private final AccountHoldRepository accountHoldRepository;
    private final CardHoldRefundRepository cardHoldRefundRepository;
    private final AccountNumberAlgorithmService accountNumberAlgorithmService;
    private final AuditLogService auditLogService;
    private final com.cba.audit.DecisionReasonService decisionReasons;
    private final ApplicationEventPublisher eventPublisher;
    private final GlobalConfigurationRepository globalConfigRepository;
    private final AccountGlPosting accountGlPosting;
    private final com.cba.account.term.DepositAccountTermRepository termRepository;
    private final com.cba.account.term.RecurringDeposits recurringDeposits;
    private final com.cba.account.interest.SavingsInterestService savingsInterest;
    private final com.cba.product.RateChartService rateCharts;

    @Transactional
    public AccountResponse openAccount(OpenAccountRequest request) {
        Customer customer = customerRepository.findById(request.customerId())
            .orElseThrow(() -> CbaException.notFound("Customer", request.customerId()));

        if (customer.getKycStatus() != KycStatus.ACTIVE) {
            throw CbaException.badRequest("CUSTOMER_NOT_KYC_ACTIVE",
                "Customer must complete KYC before opening an account");
        }

        DepositProduct product = depositProductRepository.findById(request.productId())
            .orElseThrow(() -> CbaException.notFound("DepositProduct", request.productId()));

        Account account = new Account();
        account.setAccountNumber(accountNumberAlgorithmService.generate(request.accountType(), "001"));
        account.setCustomer(customer);
        account.setProduct(product);
        account.setAccountType(request.accountType());
        // An account is in its product's currency (C.1, decision D1a): the product's amounts —
        // minimum balance, overdraft limit, opening balance, fees — are denominated in it. A
        // foreign-currency (domiciliary) account is a product of its own (CBN FX Manual, Mem. 20).
        String productCurrency = product.getCurrencyCode();
        if (request.currencyCode() != null && !request.currencyCode().isBlank()
                && !com.cba.common.money.CurrencyCodes.require(request.currencyCode(), "currencyCode")
                        .equals(productCurrency)) {
            throw CbaException.badRequest("CURRENCY_MISMATCH",
                    "Product " + product.getName() + " is in " + productCurrency
                            + "; open the account on a product in " + request.currencyCode().trim().toUpperCase(Locale.ROOT));
        }
        account.setCurrencyCode(productCurrency);

        // The product decides what the account is: the request's type must agree with it (it used to be taken
        // from the request, so a FIXED_DEPOSIT product could open a "SAVINGS" account and the reverse).
        if (!request.accountType().name().equals(product.getAccountType().name())) {
            throw CbaException.badRequest("ACCOUNT_TYPE_MISMATCH",
                    "Product " + product.getName() + " opens " + product.getAccountType() + " accounts, not " + request.accountType());
        }
        DepositAccountTerm term = request.accountType() == AccountType.FIXED_DEPOSIT
                ? newTerm(request, product, customer)
                : request.accountType() == AccountType.RECURRING_DEPOSIT ? newRecurringTerm(request, product, customer) : null;
        account.setTermDeposit(term != null);

        Account saved = accountRepository.save(account);
        if (term != null) {
            term.setAccount(saved);
            termRepository.save(term);
        }

        auditLogService.log("ACCOUNT", saved.getId().toString(), "OPENED", null,
                term == null
                        ? AuditValues.of("customerId", request.customerId(), "productId", request.productId(),
                                "accountType", request.accountType(), "currencyCode", productCurrency)
                        : AuditValues.of("customerId", request.customerId(), "productId", request.productId(),
                                "accountType", request.accountType(), "currencyCode", productCurrency,
                                "depositAmount", term.getPrincipal(), "bookedRate", term.getBookedRate(),
                                "rateChartId", term.getRateChartId(),
                                "depositPeriod", term.getDepositPeriod(), "depositPeriodType", term.getDepositPeriodType(),
                                "maturityInstruction", term.getMaturityInstruction(),
                                "instalmentAmount", term.getInstalmentAmount(),
                                "interestPayout", term.getInterestPayout(),
                                "interestPayoutAccountId", term.getInterestPayoutAccountId()));
        eventPublisher.publishEvent(new AccountEvent(this, saved.getId(), AccountEvent.Type.OPENED));

        log.info("Account opened: {} for customer {}", saved.getAccountNumber(), customer.getExternalId());
        return toResponse(saved);
    }

    /**
     * The term of a new term deposit (PR 3a), checked against the product's ranges before anything is stored: the
     * amount and term within them (terms compared by the date they end), a maturity instruction, and for
     * TRANSFER_TO_SAVINGS / RENEW_PRINCIPAL a target that is another account of the same customer and currency.
     * The rate is booked now — a later product rate change never reprices the deposit.
     */
    private DepositAccountTerm newTerm(OpenAccountRequest request, DepositProduct product, Customer customer) {
        com.cba.deposit.AccountApplicationRules.requireAmountWithin(request.depositAmount(),
                product.getMinDepositAmount(), product.getMaxDepositAmount(), "depositAmount");
        com.cba.deposit.AccountApplicationRules.requireTermWithin(BankTime.today(),
                request.depositPeriod() == null ? 0 : request.depositPeriod(), request.depositPeriodType(),
                product.getMinDepositTerm() == null ? 0 : product.getMinDepositTerm(), product.getMinDepositTermType(),
                product.getMaxDepositTerm(), product.getMaxDepositTermType());
        UUID target = request.maturityTargetAccountId();
        requireMaturityInstruction(request.maturityInstruction(), target, customer.getId(), product.getCurrencyCode());
        com.cba.product.InterestPayoutFrequency payout = requireInterestPayout(request.interestPayout(),
                request.interestPayoutAccountId(), customer.getId(), product, false);
        DepositAccountTerm term = new DepositAccountTerm();
        term.setInterestPayout(payout);
        term.setInterestPayoutAccountId(payout.isPeriodic() ? request.interestPayoutAccountId() : null);
        term.setPrincipal(request.depositAmount());
        bookRate(term, product, request.depositAmount(), request.depositPeriod(), request.depositPeriodType());
        term.setDepositPeriod(request.depositPeriod());
        term.setDepositPeriodType(request.depositPeriodType());
        term.setMaturityInstruction(request.maturityInstruction());
        term.setMaturityTargetAccountId(target);
        term.setStatus(DepositAccountTerm.Status.PENDING);
        return term;
    }

    /**
     * The term of a new recurring deposit (PR 3e, R2a): an instalment within the product's instalment range
     * ({@code min/maxDepositAmount}), a term within its range, and an instruction that doesn't renew (R5a). The
     * frequency is copied from the product, so a later product change never reshapes the schedule; the rate is
     * booked now. Its principal starts as the first instalment, paid at activation.
     */
    private DepositAccountTerm newRecurringTerm(OpenAccountRequest request, DepositProduct product, Customer customer) {
        if (product.getRecurringFrequency() == null || product.getRecurringFrequencyType() == null) {
            throw CbaException.badRequest("RECURRING_FREQUENCY_REQUIRED",
                    "Product " + product.getName() + " has no instalment frequency");
        }
        com.cba.deposit.AccountApplicationRules.requireAmountWithin(request.instalmentAmount(),
                product.getMinDepositAmount(), product.getMaxDepositAmount(), "instalmentAmount");
        com.cba.deposit.AccountApplicationRules.requireTermWithin(BankTime.today(),
                request.depositPeriod() == null ? 0 : request.depositPeriod(), request.depositPeriodType(),
                product.getMinDepositTerm() == null ? 0 : product.getMinDepositTerm(), product.getMinDepositTermType(),
                product.getMaxDepositTerm(), product.getMaxDepositTermType());
        UUID target = request.maturityTargetAccountId();
        requireMaturityInstruction(request.maturityInstruction(), target, customer.getId(), product.getCurrencyCode(), true);
        requireInterestPayout(request.interestPayout(), request.interestPayoutAccountId(), customer.getId(), product, true);
        DepositAccountTerm term = new DepositAccountTerm();
        term.setPrincipal(request.instalmentAmount());
        term.setInstalmentAmount(request.instalmentAmount());
        term.setRecurringFrequency(product.getRecurringFrequency());
        term.setRecurringFrequencyType(product.getRecurringFrequencyType());
        bookRate(term, product, request.instalmentAmount(), request.depositPeriod(), request.depositPeriodType());
        term.setDepositPeriod(request.depositPeriod());
        term.setDepositPeriodType(request.depositPeriodType());
        term.setMaturityInstruction(request.maturityInstruction());
        term.setMaturityTargetAccountId(target);
        term.setStatus(DepositAccountTerm.Status.PENDING);
        return term;
    }

    /**
     * Books the rate on a new term (deposit open items R): the product's rate chart in force today, matched on the
     * term and the amount (for a recurring deposit, instalment × instalments), or the product's rate with no chart in
     * force. {@code 400 RATE_NOT_AVAILABLE} when a chart is in force and has no band for this deposit.
     */
    private void bookRate(DepositAccountTerm term, DepositProduct product, BigDecimal amount, Integer period,
                          com.cba.product.LockInFrequencyType periodType) {
        java.time.LocalDate today = BankTime.today();
        int n = period == null ? 0 : period;
        BigDecimal band = com.cba.product.RateChartService.bandAmount(product, amount, n, periodType, today);
        com.cba.product.RateChartService.BookedRate rate = rateCharts.rateFor(product, band, n, periodType, today);
        term.setBookedRate(rate.rate());
        term.setRateChartId(rate.rateChartId());
    }

    /**
     * A recurring deposit matures into HOLD or TRANSFER_TO_SAVINGS only (PR 3e, R5a): renewing one means a new
     * schedule and a new standing arrangement, so the customer opens a new deposit instead.
     */
    public void requireMaturityInstruction(DepositAccountTerm.MaturityInstruction instruction, UUID target,
                                           UUID customerId, String currency, boolean recurring) {
        if (recurring && (instruction == DepositAccountTerm.MaturityInstruction.RENEW_PRINCIPAL
                || instruction == DepositAccountTerm.MaturityInstruction.RENEW_PRINCIPAL_AND_INTEREST)) {
            throw CbaException.badRequest("MATURITY_INSTRUCTION_NOT_ALLOWED",
                    "A recurring deposit matures into HOLD or TRANSFER_TO_SAVINGS; open a new deposit to save again");
        }
        requireMaturityInstruction(instruction, target, customerId, currency);
    }

    /**
     * What a term deposit does at maturity, and where its money goes (PR 3a, 3b). TRANSFER_TO_SAVINGS and
     * RENEW_PRINCIPAL need a target — the whole payout, or the net interest, has to go to an account the customer can
     * use; it must be the same customer's, in the deposit's currency, and not a term deposit.
     */
    public void requireMaturityInstruction(DepositAccountTerm.MaturityInstruction instruction, UUID target,
                                           UUID customerId, String currency) {
        if (instruction == null) {
            throw CbaException.badRequest("MATURITY_INSTRUCTION_REQUIRED",
                    "A term deposit needs a maturityInstruction: HOLD, TRANSFER_TO_SAVINGS, RENEW_PRINCIPAL or RENEW_PRINCIPAL_AND_INTEREST");
        }
        if (target == null && (instruction == DepositAccountTerm.MaturityInstruction.TRANSFER_TO_SAVINGS
                || instruction == DepositAccountTerm.MaturityInstruction.RENEW_PRINCIPAL)) {
            throw CbaException.badRequest("MATURITY_TARGET_REQUIRED", instruction
                    + " needs maturityTargetAccountId: the account the money goes to at maturity");
        }
        if (target != null) {
            Account t = accountRepository.findById(target)
                    .orElseThrow(() -> CbaException.badRequest("INVALID_MATURITY_TARGET", "maturityTargetAccountId " + target + " not found"));
            if (!t.getCustomer().getId().equals(customerId) || !t.getCurrencyCode().equals(currency) || t.isTermDeposit()) {
                throw CbaException.badRequest("INVALID_MATURITY_TARGET",
                        "The maturity target must be another account of the same customer, in " + currency
                                + ", that is not a term deposit");
            }
        }
    }

    /**
     * When a term deposit's interest is paid (deposit open items P1a): one of the product's choices (null =
     * AT_MATURITY); a recurring deposit pays at maturity only — it is still being paid in. MONTHLY and QUARTERLY need
     * the account the interest goes to: the same customer's, in the product's currency, not a term deposit.
     *
     * @return the payout chosen
     */
    public com.cba.product.InterestPayoutFrequency requireInterestPayout(com.cba.product.InterestPayoutFrequency payout,
                                                                         UUID payoutAccountId, UUID customerId,
                                                                         DepositProduct product, boolean recurring) {
        com.cba.product.InterestPayoutFrequency chosen =
                payout == null ? com.cba.product.InterestPayoutFrequency.AT_MATURITY : payout;
        if (!chosen.isPeriodic()) return chosen;
        if (recurring || !product.getAllowedInterestPayouts().contains(chosen)) {
            throw CbaException.badRequest("PAYOUT_NOT_ALLOWED", (recurring ? "A recurring deposit" : "Product "
                    + product.getName()) + " pays interest " + (recurring ? "at maturity only"
                    : "only " + product.getAllowedInterestPayouts()));
        }
        if (payoutAccountId == null) {
            throw CbaException.badRequest("PAYOUT_ACCOUNT_REQUIRED",
                    chosen + " needs interestPayoutAccountId: the account the interest is paid to");
        }
        Account t = accountRepository.findById(payoutAccountId)
                .orElseThrow(() -> CbaException.badRequest("INVALID_PAYOUT_ACCOUNT",
                        "interestPayoutAccountId " + payoutAccountId + " not found"));
        if (!t.getCustomer().getId().equals(customerId) || !t.getCurrencyCode().equals(product.getCurrencyCode())
                || t.isTermDeposit()) {
            throw CbaException.badRequest("INVALID_PAYOUT_ACCOUNT",
                    "Interest is paid to another account of the same customer, in " + product.getCurrencyCode()
                            + ", that is not a term deposit");
        }
        return chosen;
    }

    /** The total of the account's active holds (liens). */
    @Transactional(readOnly = true)
    public BigDecimal activeHolds(UUID accountId) {
        return accountHoldRepository.sumActiveHoldsByAccount(accountId);
    }

    @Transactional(readOnly = true)
    public AccountResponse getAccount(UUID id) {
        return toResponse(findById(id));
    }

    @Transactional(readOnly = true)
    public Page<AccountResponse> getCustomerAccounts(UUID customerId, Pageable pageable) {
        return accountRepository.findByCustomerId(customerId, pageable).map(this::toResponse);
    }

    /** Staff account list: every account, optionally narrowed to one customer and/or one account type. */
    @Transactional(readOnly = true)
    public Page<AccountResponse> listAccounts(UUID customerId, AccountType accountType, Pageable pageable) {
        Page<Account> page;
        if (customerId != null && accountType != null) {
            page = accountRepository.findByCustomerIdAndAccountType(customerId, accountType, pageable);
        } else if (customerId != null) {
            page = accountRepository.findByCustomerId(customerId, pageable);
        } else if (accountType != null) {
            page = accountRepository.findByAccountType(accountType, pageable);
        } else {
            page = accountRepository.findAll(pageable);
        }
        return page.map(this::toResponse);
    }

    @Transactional
    public AccountResponse updateStatus(UUID id, AccountStatus newStatus) {
        Account account = findById(id);
        AccountStatus oldStatus = account.getStatus();

        if (newStatus == AccountStatus.CLOSED) {
            // Accrued savings interest is the customer's (W3a): credit it (?command=postInterest) and pay it out
            // before closing. Only a remainder below the minor unit, which can never be credited, is released.
            BigDecimal owed = com.cba.account.interest.SavingsInterestService.creditable(account);
            if (owed.signum() > 0) {
                throw CbaException.badRequest("ACCOUNT_INTEREST_NOT_CREDITED",
                    "Account " + account.getAccountNumber() + " has " + owed.toPlainString() + " " + account.getCurrencyCode()
                        + " of interest accrued: post the interest and pay it out before closing");
            }
            if (account.getBalance().compareTo(BigDecimal.ZERO) != 0) {
                throw CbaException.badRequest("ACCOUNT_NOT_ZERO_BALANCE",
                    "Account balance must be zero before closing");
            }
            BigDecimal activeHolds = accountHoldRepository.sumActiveHoldsByAccount(id);
            if (activeHolds.compareTo(BigDecimal.ZERO) > 0) {
                throw CbaException.badRequest("ACCOUNT_HAS_ACTIVE_HOLDS",
                    "Release all holds before closing the account");
            }
            account.setClosedDate(BankTime.today());
            savingsInterest.releaseRemainder(account, BankTime.today());
        }

        account.setStatus(newStatus);
        Account saved = accountRepository.save(account);
        auditLogService.log("ACCOUNT", id.toString(), "STATUS_CHANGED",
            oldStatus.name(), newStatus.name());

        return toResponse(saved);
    }

    @Transactional
    public AccountResponse approveAccount(UUID id) {
        Account account = findById(id);
        if (account.getStatus() != AccountStatus.SUBMITTED) {
            throw CbaException.badRequest("INVALID_TRANSITION",
                "Only SUBMITTED accounts can be approved (current: " + account.getStatus() + ")");
        }
        account.setStatus(AccountStatus.APPROVED);
        Account saved = accountRepository.save(account);
        auditLogService.log("ACCOUNT", id.toString(), "APPROVED",
            AccountStatus.SUBMITTED.name(), AccountStatus.APPROVED.name());
        return toResponse(saved);
    }

    @Transactional
    public AccountResponse activateAccount(UUID id) {
        Account account = findById(id);
        if (account.getStatus() != AccountStatus.APPROVED) {
            throw CbaException.badRequest("INVALID_TRANSITION",
                "Only APPROVED accounts can be activated (current: " + account.getStatus() + ")");
        }
        if (account.isTermDeposit()) {
            throw CbaException.badRequest("FUNDING_REQUIRED",
                "A term deposit is activated with its principal: send fundingAccountId or tellerSessionId");
        }

        if (isConfigEnabled("enforce-min-required-opening-balance")) {
            DepositProduct p = account.getProduct();
            BigDecimal minOpen = p != null ? p.getMinRequiredOpeningBalance() : null;
            if (minOpen != null && minOpen.compareTo(BigDecimal.ZERO) > 0
                    && account.getBalance().compareTo(minOpen) < 0) {
                throw CbaException.badRequest("BELOW_MIN_OPENING_BALANCE",
                    "Account balance " + account.getBalance()
                    + " does not meet the minimum required opening balance of " + minOpen
                    + " for product '" + p.getName() + "'");
            }
        }

        account.setStatus(AccountStatus.ACTIVE);
        Account saved = accountRepository.save(account);
        auditLogService.log("ACCOUNT", id.toString(), "ACTIVATED",
            AccountStatus.APPROVED.name(), AccountStatus.ACTIVE.name());
        eventPublisher.publishEvent(new AccountEvent(this, saved.getId(), AccountEvent.Type.OPENED));
        return toResponse(saved);
    }

    @Transactional
    public AccountResponse rejectAccount(UUID id) {
        Account account = findById(id);
        if (account.getStatus() != AccountStatus.SUBMITTED) {
            throw CbaException.badRequest("INVALID_TRANSITION",
                "Only SUBMITTED accounts can be rejected (current: " + account.getStatus() + ")");
        }
        account.setStatus(AccountStatus.REJECTED);
        Account saved = accountRepository.save(account);
        auditLogService.log("ACCOUNT", id.toString(), "REJECTED",
            AccountStatus.SUBMITTED.name(), AccountStatus.REJECTED.name());
        return toResponse(saved);
    }

    @Transactional
    public AccountResponse reactivateAccount(UUID id) {
        Account account = findById(id);
        if (account.getStatus() != AccountStatus.DORMANT) {
            throw CbaException.badRequest("INVALID_TRANSITION",
                "Only DORMANT accounts can be reactivated (current: " + account.getStatus() + ")");
        }
        account.setStatus(AccountStatus.ACTIVE);
        Account saved = accountRepository.save(account);
        auditLogService.log("ACCOUNT", id.toString(), "REACTIVATED",
            AccountStatus.DORMANT.name(), AccountStatus.ACTIVE.name());
        return toResponse(saved);
    }

    // ── Teller operations ─────────────────────────────────────────────────────

    @Transactional
    public TransactionResponse deposit(UUID accountId, BigDecimal amount, String description, String createdBy) {
        Account account = accountRepository.findByIdWithLock(accountId)
            .orElseThrow(() -> CbaException.notFound("Account", accountId));

        // Allow deposits on DORMANT accounts (credits can always come in)
        if (account.getStatus() != AccountStatus.ACTIVE && account.getStatus() != AccountStatus.DORMANT) {
            throw CbaException.badRequest("ACCOUNT_NOT_ACTIVE",
                "Account " + account.getAccountNumber() + " is " + account.getStatus());
        }
        DepositAccountTerm instalmentTerm = instalmentTermOrRequireUnlocked(account);
        if (instalmentTerm != null) recurringDeposits.requireRoom(instalmentTerm, amount);

        BigDecimal before = account.getBalance();
        account.credit(amount);
        accountRepository.save(account);

        String reference = referenceNumbers.next(ReferenceKind.TRANSACTION);
        Transaction tx = Transaction.of(account, TransactionType.DEPOSIT, amount,
            account.getBalance(), description, reference, createdBy);
        // DR Cash at Teller / CR savings control (or overdraft portfolio). Same transaction:
        // a missing GL mapping rejects the deposit instead of leaving it unposted.
        accountGlPosting.postCashMovement(account, before, BankTime.today(),
            "Cash deposit " + account.getAccountNumber(), reference);
        Transaction saved = transactionRepository.save(tx);
        if (instalmentTerm != null) recurringDeposits.record(instalmentTerm, amount, BankTime.today(), saved.getId());
        return toTransactionResponse(saved);
    }

    @Transactional
    public TransactionResponse withdraw(UUID accountId, BigDecimal amount, String description, String createdBy) {
        Account account = accountRepository.findByIdWithLock(accountId)
            .orElseThrow(() -> CbaException.notFound("Account", accountId));

        BigDecimal effectiveAvailable = checkDebitAllowed(account, amount);
        BigDecimal before = account.getBalance();
        account.debit(amount, effectiveAvailable);
        accountRepository.save(account);

        String reference = referenceNumbers.next(ReferenceKind.TRANSACTION);
        Transaction tx = Transaction.of(account, TransactionType.WITHDRAWAL, amount,
            account.getBalance(), description, reference, createdBy);
        accountGlPosting.postCashMovement(account, before, BankTime.today(),
            "Cash withdrawal " + account.getAccountNumber(), reference);
        return toTransactionResponse(transactionRepository.save(tx));
    }

    // ── Movements for another sub-ledger (loans) ──────────────────────────────

    /**
     * A deposit-account balance change made for another sub-ledger. The caller posts the
     * journal, in the same transaction, from {@code account} (already holding the new
     * balance) and {@code before}: the other side of the entry belongs to its sub-ledger.
     */
    public record BalanceChange(Account account, BigDecimal before, Transaction transaction) {}

    /**
     * Debits the account under the same rules as a withdrawal (status, lock-in, holds,
     * minimum balance, overdraft). Requires the caller's transaction, so the balance never
     * changes without the caller's journal.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public BalanceChange debitForSubledger(UUID accountId, BigDecimal amount, TransactionType type,
                                           String description, String reference, String createdBy) {
        Account account = accountRepository.findByIdWithLock(accountId)
            .orElseThrow(() -> CbaException.notFound("Account", accountId));
        BigDecimal effectiveAvailable = checkDebitAllowed(account, amount);
        BigDecimal before = account.getBalance();
        account.debit(amount, effectiveAvailable);
        accountRepository.save(account);
        Transaction tx = transactionRepository.save(Transaction.of(account, type, amount,
            account.getBalance(), description, reference, createdBy));
        return new BalanceChange(account, before, tx);
    }

    /** Credits an ACTIVE account for another sub-ledger; see {@link #debitForSubledger}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public BalanceChange creditForSubledger(UUID accountId, BigDecimal amount, TransactionType type,
                                            String description, String reference, String createdBy) {
        Account account = accountRepository.findByIdWithLock(accountId)
            .orElseThrow(() -> CbaException.notFound("Account", accountId));
        validateAccountActive(account);
        requireCreditUnrestricted(account);
        BigDecimal before = account.getBalance();
        account.credit(amount);
        accountRepository.save(account);
        Transaction tx = transactionRepository.save(Transaction.of(account, type, amount,
            account.getBalance(), description, reference, createdBy));
        return new BalanceChange(account, before, tx);
    }

    /**
     * What a card authorization may spend (card-service, debit cards): the same rules as a
     * withdrawal ({@link #checkDebitAllowed}), answered instead of enforced. Read-only.
     */
    @Transactional(readOnly = true)
    public CardFunds cardFunds(UUID accountId) {
        Account account = findById(accountId);
        String reason = account.getStatus() != AccountStatus.ACTIVE ? "ACCOUNT_NOT_ACTIVE"
                : lockinExpiry(account) != null ? "ACCOUNT_IN_LOCKIN_PERIOD"
                : termLocked(account) ? "TERM_DEPOSIT_LOCKED"
                : null;
        BigDecimal available = reason == null ? spendable(account).max(BigDecimal.ZERO) : BigDecimal.ZERO;
        return new CardFunds(account.getId(), account.getCurrencyCode(), available, reason == null, reason);
    }

    /** Balance − active holds − the effective floor (minimum balance, or minus the overdraft limit). */
    private BigDecimal spendable(Account account) {
        BigDecimal onHold = accountHoldRepository.sumActiveHoldsByAccount(account.getId());
        return account.getBalance().subtract(onHold).subtract(account.computeEffectiveFloor());
    }

    /** The product lock-in's end date while it is enforced and still running; otherwise null (term pre-closure, 3c). */
    public LocalDate lockinEnds(Account account) {
        return lockinExpiry(account);
    }

    /** The lock-in end date when lock-in is enforced and still running; otherwise null. */
    private LocalDate lockinExpiry(Account account) {
        if (!isConfigEnabled("enforce-lockin-period-withdrawal")) return null;
        LocalDate expiry = computeLockinExpiry(account.getProduct(), account.getOpenedDate());
        return expiry != null && !BankTime.today().isAfter(expiry) ? expiry : null;
    }

    /** Withdrawal rules; returns the effective available balance the debit may use. */
    private BigDecimal checkDebitAllowed(Account account, BigDecimal amount) {
        validateAccountActive(account);
        requireDebitUnrestricted(account);

        BigDecimal floor = account.computeEffectiveFloor();
        BigDecimal effectiveAvailable = spendable(account);
        if (effectiveAvailable.compareTo(amount) < 0) {
            String msg = floor.compareTo(BigDecimal.ZERO) > 0
                ? "Withdrawal would breach minimum balance requirement of " + floor
                : "Insufficient available balance (available: " + effectiveAvailable + ")";
            throw CbaException.badRequest("BELOW_MINIMUM_BALANCE", msg);
        }
        return effectiveAvailable;
    }

    /**
     * The rules that stop money leaving an account whatever its balance: the product's lock-in (when enforced) and a
     * running term (PR 3a). Every debit path applies them — transfers did not until PR 3a, so money could leave a
     * locked-in account by transfer though not by withdrawal.
     */
    public void requireDebitUnrestricted(Account account) {
        LocalDate lockin = lockinExpiry(account);
        if (lockin != null) {
            throw CbaException.badRequest("ACCOUNT_IN_LOCKIN_PERIOD",
                "Withdrawals are not permitted until the lock-in period ends on " + lockin);
        }
        if (termLocked(account)) {
            throw CbaException.badRequest("TERM_DEPOSIT_LOCKED",
                "Account " + account.getAccountNumber() + " is a term deposit: money leaves it only at maturity or by pre-closure");
        }
    }

    /**
     * A running term deposit takes no money in either: a fixed deposit was funded once, at activation (PR 3a, D5a);
     * a recurring deposit takes its instalments only, by {@code payInstalment}, a counter deposit or a transfer
     * ({@link #instalmentTermOrRequireUnlocked}, PR 3e) — never a loan disbursement, refund or other sub-ledger credit.
     */
    public void requireCreditUnrestricted(Account account) {
        if (termLocked(account)) {
            throw CbaException.badRequest("TERM_DEPOSIT_LOCKED", account.getAccountType() == AccountType.RECURRING_DEPOSIT
                ? "Account " + account.getAccountNumber() + " is a recurring deposit: it takes its instalments only "
                        + "(payInstalment, a deposit or a transfer)"
                : "Account " + account.getAccountNumber() + " is a term deposit: it takes no further deposits");
        }
    }

    /**
     * The gate for money in through a counter deposit, teller cash or a transfer (PR 3e, R1a). A running recurring
     * deposit takes its instalments here: its term is returned so the caller records the payment
     * ({@link com.cba.account.term.RecurringDeposits#record}) once credited, in the same transaction — which also
     * refuses more than the schedule still expects. Any other running term deposit is locked; other accounts pass.
     */
    public DepositAccountTerm instalmentTermOrRequireUnlocked(Account account) {
        if (account.getAccountType() == AccountType.RECURRING_DEPOSIT && account.isTermDeposit()) {
            DepositAccountTerm running = termRepository.findFirstByAccountIdAndStatusIn(account.getId(),
                    List.of(DepositAccountTerm.Status.ACTIVE)).orElse(null);
            if (running != null && running.isRecurring()) return running;
        }
        requireCreditUnrestricted(account);
        return null;
    }

    /**
     * Payment reversal (PR 3e): money paid into a running term deposit can't be pulled back out by reversing the
     * payment — the term keeps the instalment and its interest; the customer closes the deposit early instead.
     */
    public void requireTermNotRunning(Account account) {
        if (termLocked(account)) {
            throw CbaException.badRequest("TERM_DEPOSIT_LOCKED", "Account " + account.getAccountNumber()
                    + " is a running term deposit: a payment into it can't be reversed; close the deposit early instead");
        }
    }

    private boolean termLocked(Account account) {
        return account.isTermDeposit()
                && termRepository.existsByAccountIdAndStatus(account.getId(), DepositAccountTerm.Status.ACTIVE);
    }

    // ── Card holds (card-service) ─────────────────────────────────────────────

    /** Days a card authorization's hold reserves funds (the scheme authorization lifetime). */
    @org.springframework.beans.factory.annotation.Value("${card.hold-expiry-days:7}")
    private int cardHoldExpiryDays = 7;

    /**
     * Reserves a card authorization's amount: under the account's row lock, applies the withdrawal
     * rules and places a hold in the same transaction, so two authorizations can't both spend the
     * same balance. Idempotent on {@code reference}: a repeat returns the existing hold. A decline
     * is a result ({@code approved=false} + reason), not an error.
     */
    @Transactional
    public CardHoldResult placeCardHold(UUID accountId, CardHoldRequest request, String createdBy) {
        Account account = accountRepository.findByIdWithLock(accountId)
            .orElseThrow(() -> CbaException.notFound("Account", accountId));

        var existing = accountHoldRepository.findByAccountIdAndExternalReference(accountId, request.reference());
        if (existing.isPresent()) {
            // A repeat is a retry only if it asks for the same amount: otherwise it's a different
            // authorization reusing the key, and approving it would cover it with the wrong hold.
            AccountHold h = existing.get();
            String why = h.getStatus() != AccountHoldStatus.ACTIVE ? "HOLD_RELEASED"
                    : h.getAmount().compareTo(request.amount()) != 0 ? "REFERENCE_CONFLICT"
                    : null;
            return new CardHoldResult(why == null, h.getId(), h.getExternalReference(), h.getStatus().name(),
                    why, spendable(account).max(BigDecimal.ZERO));
        }

        String reason = account.getStatus() != AccountStatus.ACTIVE ? "ACCOUNT_NOT_ACTIVE"
                : lockinExpiry(account) != null ? "ACCOUNT_IN_LOCKIN_PERIOD"
                : termLocked(account) ? "TERM_DEPOSIT_LOCKED"
                : !account.getCurrencyCode().equalsIgnoreCase(request.currencyCode()) ? "CURRENCY_MISMATCH"
                : spendable(account).compareTo(request.amount()) < 0 ? "INSUFFICIENT_FUNDS"
                : null;
        if (reason != null) {
            return new CardHoldResult(false, null, request.reference(), null, reason,
                    reason.startsWith("ACCOUNT_") ? BigDecimal.ZERO : spendable(account).max(BigDecimal.ZERO));
        }

        AccountHold hold = new AccountHold();
        hold.setAccount(account);
        hold.setAmount(request.amount());
        hold.setReason("Card authorization " + request.reference());
        hold.setExternalReference(request.reference());
        hold.setReferenceNumber(referenceNumbers.next(ReferenceKind.CARD_HOLD));
        hold.setExpiryDate(BankTime.today().plusDays(cardHoldExpiryDays));
        hold.setCreatedBy(createdBy);
        AccountHold saved = accountHoldRepository.saveAndFlush(hold);
        auditLogService.log("ACCOUNT_HOLD", saved.getId().toString(), "CARD_HOLD_PLACED", null,
            "amount=" + request.amount() + " reference=" + request.reference());
        return new CardHoldResult(true, saved.getId(), saved.getExternalReference(), saved.getStatus().name(), null,
                spendable(account).max(BigDecimal.ZERO));
    }

    /**
     * Clears a card authorization (card-service, at batch close): debits the account for the presented
     * amount and posts DR deposit / CR card scheme settlement payable, against the authorization's
     * hold. While the hold is live the funds are reserved, so the debit doesn't re-apply the status
     * and lock-in rules the authorization passed. A late presentment (hold expired) is no longer
     * covered: the withdrawal rules apply in full and a refusal is returned, never force-posted.
     * Idempotent: the same amount again returns the first result. A decline is a result, not an error.
     */
    @Transactional
    public CardHoldResult captureCardHold(UUID accountId, String reference, CardCaptureRequest request,
                                          String capturedBy) {
        Account account = accountRepository.findByIdWithLock(accountId)
            .orElseThrow(() -> CbaException.notFound("Account", accountId));
        var existing = accountHoldRepository.findByAccountIdAndExternalReference(accountId, reference);
        if (existing.isEmpty()) {
            return new CardHoldResult(false, null, reference, null, "HOLD_NOT_FOUND", spendable(account).max(BigDecimal.ZERO));
        }
        AccountHold hold = existing.get();
        if (hold.getStatus() == AccountHoldStatus.CAPTURED) {
            boolean repeat = hold.getCapturedAmount().compareTo(request.amount()) == 0;
            warnIfChargesDiffer(hold, request.charges());
            // The figures posted the first time: the money and the journal already exist.
            return new CardHoldResult(repeat, hold.getId(), reference, hold.getStatus().name(),
                    repeat ? null : "REFERENCE_CONFLICT", spendable(account).max(BigDecimal.ZERO)).withCharges(hold);
        }
        boolean reserved = isReserved(hold);
        String reason = hold.getStatus() == AccountHoldStatus.RELEASED || hold.getStatus() == AccountHoldStatus.REFUNDED
                    ? "HOLD_RELEASED"
                : !account.getCurrencyCode().equalsIgnoreCase(request.currencyCode()) ? "CURRENCY_MISMATCH"
                : request.amount().compareTo(hold.getAmount()) > 0 ? "AMOUNT_EXCEEDS_HOLD"
                : reserved ? null
                // Late presentment: nothing is reserved any more, so the withdrawal rules apply in full.
                : account.getStatus() != AccountStatus.ACTIVE ? "ACCOUNT_NOT_ACTIVE"
                : lockinExpiry(account) != null ? "ACCOUNT_IN_LOCKIN_PERIOD"
                : termLocked(account) ? "TERM_DEPOSIT_LOCKED"
                : spendable(account).compareTo(request.amount()) < 0 ? "INSUFFICIENT_FUNDS"
                : null;
        if (reason == null) {
            // Checked for a live hold too: the chain above stops at "reserved".
            reason = invalidCharges(account, request.amount(), request.charges());
        }
        if (reason != null) {
            return new CardHoldResult(false, hold.getId(), reference, hold.getStatus().name(), reason,
                    spendable(account).max(BigDecimal.ZERO));
        }

        // Out of ACTIVE first: spendable() counts the hold, which would block its own capture.
        hold.setStatus(AccountHoldStatus.CAPTURED);
        hold.setCapturedAmount(request.amount());
        hold.setCapturedAt(Instant.now());
        recordCharges(hold, request.charges(), request.scheme());
        accountHoldRepository.saveAndFlush(hold);
        postCardMovement(account, request.amount(), true, TransactionType.CARD_PURCHASE,
                "Card clearing " + reference, reference, capturedBy, request.charges(), false);
        auditLogService.log("ACCOUNT_HOLD", hold.getId().toString(), "CARD_HOLD_CAPTURED", null,
            "amount=" + request.amount() + " reference=" + reference + (reserved ? "" : " late=true")
                + chargesAudit(request.charges()));
        return new CardHoldResult(true, hold.getId(), reference, hold.getStatus().name(), null,
                spendable(account).max(BigDecimal.ZERO)).withCharges(hold);
    }

    /**
     * A single-message card transaction (card-service, 0200 — ATM cash): approved and completed at
     * once, so the account is debited now under the withdrawal rules and the journal posted. Recorded
     * as a CAPTURED hold row, so the reference is unique per account (idempotent retries) and a
     * reversal finds it to refund. A decline is a result, not an error.
     */
    @Transactional
    public CardHoldResult cardDebit(UUID accountId, CardDebitRequest request, String createdBy) {
        Account account = accountRepository.findByIdWithLock(accountId)
            .orElseThrow(() -> CbaException.notFound("Account", accountId));

        var existing = accountHoldRepository.findByAccountIdAndExternalReference(accountId, request.reference());
        if (existing.isPresent()) {
            AccountHold h = existing.get();
            String why = h.getStatus() == AccountHoldStatus.REFUNDED ? "HOLD_RELEASED"
                    : h.getStatus() != AccountHoldStatus.CAPTURED
                      || h.getCapturedAmount().compareTo(request.amount()) != 0 ? "REFERENCE_CONFLICT"
                    : null;
            if (why == null) warnIfChargesDiffer(h, request.charges());
            return new CardHoldResult(why == null, h.getId(), h.getExternalReference(), h.getStatus().name(),
                    why, spendable(account).max(BigDecimal.ZERO)).withCharges(h);
        }

        String reason = account.getStatus() != AccountStatus.ACTIVE ? "ACCOUNT_NOT_ACTIVE"
                : lockinExpiry(account) != null ? "ACCOUNT_IN_LOCKIN_PERIOD"
                : termLocked(account) ? "TERM_DEPOSIT_LOCKED"
                : !account.getCurrencyCode().equalsIgnoreCase(request.currencyCode()) ? "CURRENCY_MISMATCH"
                : spendable(account).compareTo(request.amount()) < 0 ? "INSUFFICIENT_FUNDS"
                : invalidCharges(account, request.amount(), request.charges());
        if (reason != null) {
            return new CardHoldResult(false, null, request.reference(), null, reason,
                    reason.startsWith("ACCOUNT_") ? BigDecimal.ZERO : spendable(account).max(BigDecimal.ZERO));
        }

        AccountHold hold = new AccountHold();
        hold.setAccount(account);
        hold.setAmount(request.amount());
        hold.setReason("Card debit " + request.reference());
        hold.setExternalReference(request.reference());
        hold.setReferenceNumber(referenceNumbers.next(ReferenceKind.CARD_DEBIT));
        hold.setStatus(AccountHoldStatus.CAPTURED);
        hold.setCapturedAmount(request.amount());
        hold.setCapturedAt(Instant.now());
        hold.setCreatedBy(createdBy);
        recordCharges(hold, request.charges(), request.scheme());
        AccountHold saved = accountHoldRepository.saveAndFlush(hold);
        TransactionType type = request.cashWithdrawal() ? TransactionType.CARD_CASH_WITHDRAWAL : TransactionType.CARD_PURCHASE;
        postCardMovement(account, request.amount(), true, type,
                (request.cashWithdrawal() ? "Card cash withdrawal " : "Card purchase ") + request.reference(),
                request.reference(), createdBy, request.charges(), false);
        auditLogService.log("ACCOUNT_HOLD", saved.getId().toString(), "CARD_DEBIT_POSTED", null,
            "amount=" + request.amount() + " reference=" + request.reference() + chargesAudit(request.charges()));
        return new CardHoldResult(true, saved.getId(), saved.getExternalReference(), saved.getStatus().name(), null,
                spendable(account).max(BigDecimal.ZERO)).withCharges(saved);
    }

    /** A hold still reserving funds: ACTIVE and not past its expiry date (as {@code sumActiveHoldsByAccount}). */
    private static boolean isReserved(AccountHold hold) {
        return hold.getStatus() == AccountHoldStatus.ACTIVE
                && (hold.getExpiryDate() == null || !hold.getExpiryDate().isBefore(BankTime.today()));
    }

    /**
     * Interchange and scheme fees card-service computed (backlog 15b), checked before anything posts.
     * A bad figure is a decline, not a 400 — card-service treats a 4xx as unreachable and would retry.
     */
    private static String invalidCharges(Account account, BigDecimal amount, CardCharges charges) {
        int digits = currencyDigits(account.getCurrencyCode());
        for (BigDecimal v : new BigDecimal[] {charges.interchange(), charges.schemeFee()}) {
            if (v.signum() < 0 || v.stripTrailingZeros().scale() > digits || v.compareTo(amount) > 0) {
                return "INVALID_CARD_FEES";
            }
        }
        return charges.interchange().signum() > 0 && charges.direction() == null ? "INVALID_CARD_FEES" : null;
    }

    /** Stores what the debit posts, so a repeat reports it and a refund reverses it in proportion. */
    private static void recordCharges(AccountHold hold, CardCharges charges, String scheme) {
        hold.setCardScheme(scheme == null || scheme.isBlank() ? null : scheme.trim().toUpperCase(java.util.Locale.ROOT));
        if (charges.isZero()) return;
        hold.setInterchangeAmount(charges.interchange());
        hold.setInterchangeDirection(charges.interchange().signum() > 0 ? charges.direction() : null);
        hold.setSchemeFeeAmount(charges.schemeFee());
    }

    /** A repeat whose figures differ from the first: the first stand (they were posted). */
    private static void warnIfChargesDiffer(AccountHold hold, CardCharges asked) {
        CardCharges posted = CardCharges.of(hold);
        if (asked.isZero()) return;
        if (posted.interchange().compareTo(asked.interchange()) != 0
                || posted.schemeFee().compareTo(asked.schemeFee()) != 0) {
            log.warn("Card debit {} repeated with other fee figures ({} / {}); the first posting stands ({} / {})",
                    hold.getExternalReference(), asked.interchange(), asked.schemeFee(),
                    posted.interchange(), posted.schemeFee());
        }
    }

    private static String chargesAudit(CardCharges charges) {
        return charges.isZero() ? ""
                : " interchange=" + charges.interchange() + " " + charges.direction() + " schemeFee=" + charges.schemeFee();
    }

    /** {@code figure × part / whole}, at the currency's digits (HALF_UP); never more than {@code figure}. */
    private static BigDecimal prorate(BigDecimal figure, BigDecimal part, BigDecimal whole, int digits) {
        if (figure.signum() == 0 || part.compareTo(whole) >= 0) return figure;
        return figure.multiply(part).divide(whole, digits, java.math.RoundingMode.HALF_UP).min(figure);
    }

    private static int currencyDigits(String currencyCode) {
        try {
            int d = java.util.Currency.getInstance(currencyCode.toUpperCase(java.util.Locale.ROOT)).getDefaultFractionDigits();
            return d < 0 ? 4 : d;
        } catch (RuntimeException e) {
            return 4;
        }
    }

    /**
     * Moves a card amount on the account (debit, or credit for a refund), records the transaction and
     * posts the journal against the card scheme settlement payable — with the interchange and scheme
     * fees it carries — all in the caller's transaction. A debit is checked only against the spendable
     * balance (status and lock-in were decided by the caller).
     */
    private String postCardMovement(Account account, BigDecimal amount, boolean debit, TransactionType type,
                                  String description, String reference, String actor,
                                  CardCharges charges, boolean reversal) {
        BigDecimal before = account.getBalance();
        if (debit) {
            account.debit(amount, spendable(account));
        } else {
            account.credit(amount);
        }
        accountRepository.save(account);
        transactionRepository.save(Transaction.of(account, type, amount, account.getBalance(),
            description, reference, actor));
        return accountGlPosting.postCardSettlement(account, before, charges, reversal, BankTime.today(), description, reference);
    }

    /**
     * Releases a card authorization's hold (reversal). For a hold that was already completed
     * (CAPTURED: cleared, or a single-message debit) the reversal is a refund: the account is credited
     * back and the journal reversed. Idempotent: a repeated refund is reported as done; a hold that is
     * already released or expired, or was never placed, is left as is and reported with {@code approved=false}.
     */
    @Transactional
    public CardHoldResult releaseCardHold(UUID accountId, String reference, String releasedBy) {
        return releaseCardHold(accountId, reference, null, releasedBy);
    }

    /**
     * As {@link #releaseCardHold(UUID, String, String)}, with the reversal's amount, currency and key (optional):
     * a completed debit is refunded for that amount — any number of refunds, each keyed by its reversal
     * reference, up to the captured amount; and a reference never seen is recorded
     * as released (a tombstone), so a hold or debit for it that commits late — after card-service gave up
     * waiting and reversed — is refused instead of taking the customer's money.
     */
    @Transactional
    public CardHoldResult releaseCardHold(UUID accountId, String reference, CardReleaseRequest request,
                                          String releasedBy) {
        Account account = accountRepository.findByIdWithLock(accountId)
            .orElseThrow(() -> CbaException.notFound("Account", accountId));
        var existing = accountHoldRepository.findByAccountIdAndExternalReference(accountId, reference);
        if (existing.isEmpty()) {
            if (request != null && request.amount() != null) {
                AccountHold tombstone = new AccountHold();
                tombstone.setAccount(account);
                tombstone.setAmount(request.amount());
                tombstone.setReason("Reversed before it was recorded " + reference);
                tombstone.setExternalReference(reference);
                tombstone.setReferenceNumber(referenceNumbers.next(ReferenceKind.CARD_RELEASE_TOMBSTONE));
                tombstone.setStatus(AccountHoldStatus.RELEASED);
                tombstone.setReleasedAt(Instant.now());
                tombstone.setReleasedBy(releasedBy);
                tombstone.setCreatedBy(releasedBy);
                accountHoldRepository.saveAndFlush(tombstone);
                auditLogService.log("ACCOUNT_HOLD", tombstone.getId().toString(), "CARD_HOLD_RELEASED_UNSEEN", null,
                    "reference=" + reference);
            }
            return new CardHoldResult(false, null, reference, null, "HOLD_NOT_FOUND", spendable(account).max(BigDecimal.ZERO));
        }
        AccountHold hold = existing.get();
        if (hold.getStatus() == AccountHoldStatus.CAPTURED || hold.getStatus() == AccountHoldStatus.REFUNDED) {
            return refundCardDebit(account, hold, request, releasedBy);
        }
        if (hold.getStatus() != AccountHoldStatus.ACTIVE) {
            return new CardHoldResult(false, hold.getId(), reference, hold.getStatus().name(), "HOLD_NOT_ACTIVE",
                    spendable(account).max(BigDecimal.ZERO));
        }
        hold.setStatus(AccountHoldStatus.RELEASED);
        hold.setReleasedAt(java.time.Instant.now());
        hold.setReleasedBy(releasedBy);
        accountHoldRepository.saveAndFlush(hold);
        auditLogService.log("ACCOUNT_HOLD", hold.getId().toString(), "CARD_HOLD_RELEASED", null,
            "reference=" + reference);
        return new CardHoldResult(true, hold.getId(), reference, hold.getStatus().name(), null,
                spendable(account).max(BigDecimal.ZERO));
    }

    /**
     * Refunds (part of) a completed card debit: credits the amount back and posts DR card scheme settlement
     * payable / CR deposit, with this refund's share of the interchange and scheme fees. Any number of refunds
     * up to the captured amount (backlog 15d, decision D1a), each keyed by card-service's reversal reference:
     * the same reference again is a repeat (the original refund, nothing posted), any other is a new refund.
     * A release without a reference is keyed {@code LEGACY-<hold id>}, so it refunds at most once. Money owed
     * back to the customer is credited whatever the account's status, except a closed account, which can't
     * take it (reported, nothing posted). Runs under the account's row lock, so two refunds of one debit are
     * serialised and their total never passes the captured amount.
     */
    private CardHoldResult refundCardDebit(Account account, AccountHold hold, CardReleaseRequest request,
                                           String releasedBy) {
        String reference = hold.getExternalReference();
        BigDecimal captured = hold.getCapturedAmount();
        BigDecimal refundedBefore = hold.getRefundedAmount() == null ? BigDecimal.ZERO : hold.getRefundedAmount();
        String key = request != null && request.reversalReference() != null && !request.reversalReference().isBlank()
                ? request.reversalReference().trim() : "LEGACY-" + hold.getId();

        var known = cardHoldRefundRepository.findByRefundReference(key);
        if (known.isPresent()) {
            CardHoldRefund r = known.get();
            // A retry of a refund already made: done, with its own figures. The same key for another amount
            // (or another hold's refund) is not a retry — refused, never reported as credited.
            boolean repeat = r.getHoldId().equals(hold.getId())
                    && (request == null || request.amount() == null || request.amount().compareTo(r.getAmount()) == 0);
            CardHoldResult result = new CardHoldResult(repeat, hold.getId(), reference, hold.getStatus().name(),
                    repeat ? null : "ALREADY_REFUNDED", spendable(account).max(BigDecimal.ZERO)).withCharges(hold);
            return repeat ? result.withRefund(CardHoldResult.Refund.of(r, true)) : result;
        }

        // The reversal's amount: by default whatever is left; never more than is left to refund.
        BigDecimal left = captured.subtract(refundedBefore);
        BigDecimal amount = request == null || request.amount() == null ? left : request.amount();
        String reason = account.getStatus() == AccountStatus.CLOSED ? "ACCOUNT_CLOSED"
                : request != null && request.currencyCode() != null
                  && !account.getCurrencyCode().equalsIgnoreCase(request.currencyCode()) ? "CURRENCY_MISMATCH"
                : amount.signum() <= 0 || amount.compareTo(left) > 0 ? "AMOUNT_EXCEEDS_CAPTURED"
                : null;
        if (reason != null) {
            return new CardHoldResult(false, hold.getId(), reference, hold.getStatus().name(), reason,
                    reason.equals("ACCOUNT_CLOSED") ? BigDecimal.ZERO : spendable(account).max(BigDecimal.ZERO))
                    .withCharges(hold);
        }

        // Interchange and scheme fees reverse cumulatively: this refund's share is the pro rata of everything
        // refunded so far less what earlier refunds reversed — the shares add up exactly to the posted figures
        // once the debit is fully refunded (no rounding drift).
        BigDecimal refundedAfter = refundedBefore.add(amount);
        CardCharges posted = CardCharges.of(hold);
        int digits = currencyDigits(account.getCurrencyCode());
        BigDecimal interchangeBefore = hold.getInterchangeReversed() == null ? BigDecimal.ZERO : hold.getInterchangeReversed();
        BigDecimal feeBefore = hold.getSchemeFeeReversed() == null ? BigDecimal.ZERO : hold.getSchemeFeeReversed();
        BigDecimal interchangeShare = prorate(posted.interchange(), refundedAfter, captured, digits)
                .subtract(interchangeBefore).max(BigDecimal.ZERO);
        BigDecimal feeShare = prorate(posted.schemeFee(), refundedAfter, captured, digits)
                .subtract(feeBefore).max(BigDecimal.ZERO);
        CardCharges reversed = new CardCharges(interchangeShare, posted.direction(), feeShare);

        boolean full = refundedAfter.compareTo(captured) >= 0;
        hold.setStatus(full ? AccountHoldStatus.REFUNDED : AccountHoldStatus.CAPTURED);
        hold.setRefundedAmount(refundedAfter);
        hold.setRefundReference(key);
        hold.setReleasedAt(Instant.now());
        hold.setReleasedBy(releasedBy);
        if (!posted.isZero()) {
            hold.setInterchangeReversed(interchangeBefore.add(interchangeShare));
            hold.setSchemeFeeReversed(feeBefore.add(feeShare));
        }
        accountHoldRepository.saveAndFlush(hold);
        String journal = postCardMovement(account, amount, false, TransactionType.CARD_REFUND,
                "Card refund " + reference, reference, releasedBy, reversed, true);

        CardHoldRefund refund = new CardHoldRefund();
        refund.setId(UUID.randomUUID());
        refund.setHoldId(hold.getId());
        refund.setRefundReference(key);
        refund.setAmount(amount);
        refund.setInterchangeReversed(posted.isZero() ? null : interchangeShare);
        refund.setSchemeFeeReversed(posted.isZero() ? null : feeShare);
        refund.setJournalTransactionId(journal);
        refund.setCreatedBy(releasedBy);
        cardHoldRefundRepository.saveAndFlush(refund);
        auditLogService.log("ACCOUNT_HOLD", hold.getId().toString(), "CARD_DEBIT_REFUNDED", null,
            "amount=" + amount + " refunded=" + refundedAfter + " of " + captured + " reference=" + reference
                + " refundReference=" + key + chargesAudit(reversed));
        return new CardHoldResult(true, hold.getId(), reference, hold.getStatus().name(), null,
                spendable(account).max(BigDecimal.ZERO)).withCharges(hold)
                .withRefund(CardHoldResult.Refund.of(refund, false));
    }

    // ── Holds ─────────────────────────────────────────────────────────────────

    @Transactional
    public AccountHoldResponse placeHold(UUID accountId, AccountHoldRequest request, String createdBy) {
        Account account = accountRepository.findByIdWithLock(accountId)
            .orElseThrow(() -> CbaException.notFound("Account", accountId));

        validateAccountActive(account);

        BigDecimal onHold = accountHoldRepository.sumActiveHoldsByAccount(accountId);
        BigDecimal available = account.getBalance().subtract(onHold);
        BigDecimal effectiveAvailable = available.subtract(account.computeEffectiveFloor());
        if (effectiveAvailable.compareTo(request.amount()) < 0) {
            throw CbaException.badRequest("INSUFFICIENT_AVAILABLE_BALANCE",
                "Cannot place hold of " + request.amount() + "; effective available balance is " + effectiveAvailable);
        }

        AccountHold hold = new AccountHold();
        hold.setAccount(account);
        hold.setAmount(request.amount());
        hold.setReason(request.reason());
        hold.setExpiryDate(request.expiryDate());
        hold.setReferenceNumber(referenceNumbers.next(ReferenceKind.HOLD));
        hold.setCreatedBy(createdBy);

        AccountHold saved = accountHoldRepository.save(hold);
        // The reason can describe a person: it goes to decision_reasons (erasable), not to the audit or app log.
        auditLogService.log("ACCOUNT_HOLD", saved.getId().toString(), "HOLD_PLACED", null, AuditValues.of(
            "accountId", accountId, "amount", request.amount(), "expiryDate", request.expiryDate(),
            "reasonId", decisionReasons.record("ACCOUNT_HOLD", saved.getId().toString(), "HOLD_PLACED", request.reason())));

        log.info("Hold placed on account {}: {}", account.getAccountNumber(), request.amount());
        return toHoldResponse(saved);
    }

    @Transactional
    public AccountHoldResponse releaseHold(UUID accountId, UUID holdId, String releasedBy) {
        Account account = findById(accountId);
        AccountHold hold = accountHoldRepository.findById(holdId)
            .orElseThrow(() -> CbaException.notFound("AccountHold", holdId));

        if (!hold.getAccount().getId().equals(accountId)) {
            throw CbaException.notFound("AccountHold", holdId);
        }
        if (hold.getStatus() != AccountHoldStatus.ACTIVE) {
            throw CbaException.badRequest("HOLD_NOT_ACTIVE",
                "Hold " + holdId + " is already " + hold.getStatus());
        }

        hold.setStatus(AccountHoldStatus.RELEASED);
        hold.setReleasedAt(Instant.now());
        hold.setReleasedBy(releasedBy);

        AccountHold saved = accountHoldRepository.save(hold);
        auditLogService.log("ACCOUNT_HOLD", holdId.toString(), "HOLD_RELEASED",
            AccountHoldStatus.ACTIVE.name(), AccountHoldStatus.RELEASED.name());

        log.info("Hold released on account {}: {}", account.getAccountNumber(), hold.getAmount());
        return toHoldResponse(saved);
    }

    @Transactional(readOnly = true)
    public List<AccountHoldResponse> getHolds(UUID accountId) {
        findById(accountId); // existence check
        return accountHoldRepository.findByAccountIdOrderByCreatedAtDesc(accountId)
            .stream().map(this::toHoldResponse).toList();
    }

    // ── Reads ─────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Page<TransactionResponse> getTransactions(UUID accountId, Pageable pageable) {
        return transactionRepository.findByAccountId(accountId, pageable)
            .map(this::toTransactionResponse);
    }

    @Transactional(readOnly = true)
    public Page<TransactionResponse> getTransactionsByType(UUID accountId, TransactionType type, Pageable pageable) {
        return transactionRepository.findByAccountIdAndTransactionType(accountId, type, pageable)
            .map(this::toTransactionResponse);
    }

    @Transactional(readOnly = true)
    public Page<TransactionResponse> getTransactionsByDateRange(
            UUID accountId, LocalDate from, LocalDate to, Pageable pageable) {
        // Bank days (Z.1): a statement "from 1 December" starts at the bank's midnight, not 01:00 Lagos.
        Instant fromInstant = BankTime.startOf(from);
        Instant toInstant = BankTime.startOf(to.plusDays(1));
        return transactionRepository.findByAccountIdAndTransactionDateBetween(accountId, fromInstant, toInstant, pageable)
            .map(this::toTransactionResponse);
    }

    /** Returns available deposit products and account types for the new-account form. */
    @Transactional(readOnly = true)
    public Map<String, Object> getOpenAccountTemplate() {
        List<com.cba.product.DepositProduct> products = depositProductRepository.findAll();
        List<Map<String, Object>> productList = products.stream().map(p -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.getId());
            m.put("name", p.getName());
            m.put("shortName", p.getShortName());
            m.put("accountType", p.getAccountType());
            m.put("interestRate", p.getInterestRate());
            m.put("interestCompounding", p.getInterestCompounding());
            m.put("minimumBalance", p.getMinimumBalance());
            m.put("allowOverdraft", p.isAllowOverdraft());
            m.put("currencyCode", p.getCurrencyCode());
            return m;
        }).toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("depositProducts", productList);
        result.put("accountTypes", AccountType.values());
        return result;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getAccountTemplate(UUID id) {
        Account account = findById(id);
        DepositProduct product = account.getProduct();
        Map<String, Object> template = new LinkedHashMap<>();
        template.put("productId", product.getId());
        template.put("productName", product.getName());
        template.put("shortName", product.getShortName());
        template.put("accountType", account.getAccountType());
        template.put("interestRate", product.getInterestRate());
        template.put("interestCompounding", product.getInterestCompounding());
        template.put("interestPostingPeriodType", product.getInterestPostingPeriodType());
        template.put("minimumBalance", product.getMinimumBalance());
        template.put("minRequiredOpeningBalance", product.getMinRequiredOpeningBalance());
        template.put("allowOverdraft", product.isAllowOverdraft());
        template.put("overdraftLimit", product.getOverdraftLimit());
        template.put("currency", account.getCurrencyCode());
        return template;
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** Returns true when the named GlobalConfiguration exists, is_enabled=true, and boolean_value=true. */
    private boolean isConfigEnabled(String name) {
        return globalConfigRepository.findByName(name)
            .filter(c -> c.isEnabled() && Boolean.TRUE.equals(c.getBooleanValue()))
            .isPresent();
    }

    /** Computes the lock-in expiry date from a product's lock-in fields; null when no lock-in is configured. */
    private LocalDate computeLockinExpiry(DepositProduct p, LocalDate openedDate) {
        if (p == null || p.getLockinPeriodFrequency() == null || p.getLockinPeriodFrequencyType() == null) return null;
        int freq = p.getLockinPeriodFrequency();
        return switch (p.getLockinPeriodFrequencyType()) {
            case DAYS   -> openedDate.plusDays(freq);
            case WEEKS  -> openedDate.plusWeeks(freq);
            case MONTHS -> openedDate.plusMonths(freq);
            case YEARS  -> openedDate.plusYears(freq);
        };
    }

    /** A term deposit's interest accrues nightly at its booked rate and is paid at maturity — never savings interest. */
    private static void requireSavingsInterest(Account account) {
        if (account.isTermDeposit()) {
            throw CbaException.badRequest("TERM_DEPOSIT_INTEREST",
                "Account " + account.getAccountNumber() + " is a term deposit: its interest accrues nightly and is paid at maturity");
        }
    }

    private void validateAccountActive(Account account) {
        if (account.getStatus() != AccountStatus.ACTIVE) {
            throw CbaException.badRequest("ACCOUNT_NOT_ACTIVE",
                "Account " + account.getAccountNumber() + " is " + account.getStatus());
        }
    }

    // ── Interest operations ───────────────────────────────────────────────────

    /**
     * What {@code ?command=postInterest} would credit now: the interest accrued so far in whole minor units, the
     * withholding tax on it and the net, plus when the next period-end credit is due (W3a). {@code projectedDailyInterest}
     * (one night on today's balance) stays for the screen that still reads it.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> calculateInterest(UUID id) {
        Account account = findById(id);
        requireSavingsInterest(account);
        if (account.getStatus() != AccountStatus.ACTIVE)
            throw CbaException.badRequest("ACCOUNT_NOT_ACTIVE",
                "Interest can only be calculated on ACTIVE accounts");
        BigDecimal rate = account.getProduct() != null ? account.getProduct().getInterestRate() : BigDecimal.ZERO;
        var preview = savingsInterest.preview(account, BankTime.today());
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("accountId", id);
        result.put("accountNumber", account.getAccountNumber());
        result.put("currencyCode", account.getCurrencyCode());
        result.put("currentBalance", account.getBalance());
        result.put("annualInterestRate", rate != null ? rate : BigDecimal.ZERO);
        result.put("projectedDailyInterest", computeDailyInterest(account));
        result.put("interestAccrued", preview.accrued());
        result.put("interestAccruedThrough", preview.accruedThrough());
        result.put("creditableInterest", preview.creditable());
        result.put("withholdingTax", preview.withholdingTax());
        result.put("netInterest", preview.net());
        result.put("postingPeriod", preview.postingPeriod());
        result.put("nextPostingDate", preview.nextPostingDate());
        return result;
    }

    /**
     * Credits the interest accrued so far, net of withholding tax (W3a) — at the customer's request or before closing.
     * Until W it credited one more day's interest on today's balance, gross.
     */
    @Transactional
    public AccountResponse postInterest(UUID id) {
        Account account = accountRepository.findByIdWithLock(id)
            .orElseThrow(() -> CbaException.notFound("Account", id));
        requireSavingsInterest(account);
        if (account.getStatus() != AccountStatus.ACTIVE)
            throw CbaException.badRequest("ACCOUNT_NOT_ACTIVE",
                "Interest can only be posted to ACTIVE accounts");
        LocalDate today = BankTime.today();
        var credited = savingsInterest.credit(account, today, "M" + today + "-" + referenceNumbers.next(
            com.cba.common.reference.ReferenceKind.TRANSACTION));
        if (credited.interest().signum() <= 0)
            throw CbaException.badRequest("NO_INTEREST_DUE",
                "No interest to credit — nothing has accrued since the last credit");
        auditLogService.log("ACCOUNT", id.toString(), "POST_INTEREST", null,
            AuditValues.of("interest", credited.interest(), "withholdingTax", credited.tax(),
                "source", "MANUAL"));
        return toResponse(account);
    }

    /** One night's interest on today's balance at the product rate — the old manual posting, now a projection only. */
    private BigDecimal computeDailyInterest(Account account) {
        if (account.getProduct() == null) return BigDecimal.ZERO;
        BigDecimal rate = account.getProduct().getInterestRate();
        if (rate == null || rate.compareTo(BigDecimal.ZERO) == 0) return BigDecimal.ZERO;
        if (account.getBalance().compareTo(BigDecimal.ZERO) <= 0) return BigDecimal.ZERO;
        return account.getBalance()
            .multiply(rate)
            .divide(BigDecimal.valueOf(100L * 365), 4, RoundingMode.HALF_UP);
    }

    private Account findById(UUID id) {
        return accountRepository.findById(id)
            .orElseThrow(() -> CbaException.notFound("Account", id));
    }

    AccountResponse toResponse(Account a) {
        BigDecimal onHold = accountHoldRepository.sumActiveHoldsByAccount(a.getId());
        BigDecimal available = a.getBalance().subtract(onHold);
        String customerName = a.getCustomer().getFirstName() + " " + a.getCustomer().getLastName();
        var p = a.getProduct();
        LocalDate lockinExpiry = computeLockinExpiry(p, a.getOpenedDate());
        return new AccountResponse(
            a.getId(), a.getAccountNumber(), a.getCustomer().getId(),
            customerName, p.getName(),
            a.getAccountType(), a.getStatus(), a.getBalance(),
            available, onHold,
            a.getCurrencyCode(), a.getOpenedDate(), a.getClosedDate(),
            a.getLastTransactionDate(), a.getCreatedAt(),
            p.isAllowOverdraft(), p.getOverdraftLimit(), p.getMinimumBalance(),
            lockinExpiry,
            a.isTermDeposit() ? termRepository.findFirstByAccountIdOrderByCreatedAtDesc(a.getId())
                    .map(this::toTermResponse).orElse(null) : null,
            a.isTermDeposit() ? null : savingsInterestOf(a)
        );
    }

    private static AccountResponse.SavingsInterest savingsInterestOf(Account a) {
        var period = com.cba.account.interest.SavingsInterestService.postingPeriod(a.getProduct());
        return new AccountResponse.SavingsInterest(a.getInterestAccrued(), a.getInterestAccruedThrough(), period.name(),
            com.cba.account.interest.SavingsInterestService.nextPeriodEnd(period, BankTime.today()));
    }

    AccountResponse.Term toTermResponse(DepositAccountTerm t) {
        com.cba.account.term.RecurringDeposits.Schedule rd = null;
        if (t.isRecurring()) {
            // An ended term is measured on the day it ended: instalments after a pre-closure were never owed.
            LocalDate on = t.getClosedOn() != null && t.getClosedOn().isBefore(BankTime.today()) ? t.getClosedOn() : BankTime.today();
            rd = recurringDeposits.schedule(t, on);
        }
        return new AccountResponse.Term(t.getStatus().name(), t.getPrincipal(), t.getBookedRate(),
                t.getDepositPeriod(), t.getDepositPeriodType().name(), t.getStartDate(), t.getMaturityDate(),
                t.getMaturityInstruction().name(), t.getMaturityTargetAccountId(), t.getInterestAccrued(),
                t.getInterestAccruedThrough(), t.getRenewalCount(), t.getClosedOn(), t.getPaidRate(),
                t.getInstalmentAmount(), t.getRecurringFrequency(),
                t.getRecurringFrequencyType() == null ? null : t.getRecurringFrequencyType().name(),
                rd == null ? null : rd.instalmentsTotal(), rd == null ? null : rd.instalmentsPaid(),
                rd == null ? null : rd.instalmentsMissed(), rd == null ? null : rd.amountOverdue(),
                rd == null ? null : rd.nextDueDate(), rd == null ? null : rd.totalPaidIn(),
                t.getInterestPayout().name(), t.getInterestPayoutAccountId(), t.getInterestPaid(),
                t.getInterestPaidThrough(),
                t.getStatus() == DepositAccountTerm.Status.ACTIVE ? com.cba.account.term.PayoutDates.next(t) : null,
                t.getRateChartId());
    }

    private AccountHoldResponse toHoldResponse(AccountHold h) {
        return new AccountHoldResponse(
            h.getId(), h.getAccount().getId(),
            h.getAmount(), h.getReason(), h.getReferenceNumber(),
            h.getStatus(), h.getExpiryDate(),
            h.getReleasedAt(), h.getReleasedBy(),
            h.getCreatedAt(), h.getCreatedBy()
        );
    }

    TransactionResponse toTransactionResponse(Transaction t) {
        return new TransactionResponse(
            t.getId(), t.getTransactionType(), t.getAmount(),
            t.getRunningBalance(), t.getCurrencyCode(),
            t.getDescription(), t.getReferenceNumber(),
            t.getTransactionDate(), t.getValueDate()
        );
    }
}
