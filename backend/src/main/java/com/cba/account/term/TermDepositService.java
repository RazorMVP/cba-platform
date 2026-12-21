package com.cba.account.term;

import com.cba.account.Account;
import com.cba.account.AccountGlPosting;
import com.cba.account.AccountRepository;
import com.cba.account.AccountService;
import com.cba.account.AccountStatus;
import com.cba.account.Transaction;
import com.cba.account.TransactionRepository;
import com.cba.account.TransactionType;
import com.cba.account.dto.AccountResponse;
import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import com.cba.common.reference.ReferenceKind;
import com.cba.common.reference.ReferenceNumbers;
import com.cba.common.time.BankTime;
import com.cba.deposit.AccountApplicationRules;
import com.cba.notification.AccountEvent;
import com.cba.account.interest.DayCount;
import com.cba.product.DaysInYearType;
import com.cba.teller.TellerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Term deposits on the deposit-account engine (GL posting PR 3a; plan docs/plans/2026-12-21-gl-pr3-term-deposits.md).
 *
 * <p><b>Activation (D5a)</b> funds the deposit once, with exactly its principal, from the customer's own account or
 * teller cash, and starts the term that day. Until maturity the account takes no money in or out
 * ({@code TERM_DEPOSIT_LOCKED}, {@link AccountService#requireDebitUnrestricted}).
 *
 * <p><b>Accrual</b> runs nightly: interest for every day held at the booked rate is owed, not paid — DR interest
 * expense / CR Interest Payable (GL 2003); IFRS 9 §4.2.1 and Appendix A (amortised cost). It is computed as the
 * cumulative interest from the start date to the day accrued through, so a rerun or a missed night posts exactly the
 * difference and rounding never drifts.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TermDepositService {

    private final AccountRepository accountRepository;
    private final DepositAccountTermRepository termRepository;
    private final AccountService accountService;
    private final AccountGlPosting accountGlPosting;
    private final TellerService tellerService;
    private final TransactionRepository transactionRepository;
    private final ReferenceNumbers referenceNumbers;
    private final AuditLogService auditLogService;
    private final ApplicationEventPublisher eventPublisher;
    private final RecurringDeposits recurringDeposits;
    private final TermDepositContributionRepository contributionRepository;

    /** How a term deposit's principal comes in at activation: one of the two. */
    public record ActivateRequest(UUID fundingAccountId, UUID tellerSessionId) {}

    /**
     * {@code ?command=activate}. An account without a term activates as before; a term deposit must be funded.
     */
    @Transactional
    public AccountResponse activate(UUID accountId, ActivateRequest request, String actor) {
        Account peek = accountRepository.findById(accountId).orElseThrow(() -> CbaException.notFound("Account", accountId));
        if (!peek.isTermDeposit()) return accountService.activateAccount(accountId);

        UUID fundingId = request == null ? null : request.fundingAccountId();
        UUID sessionId = request == null ? null : request.tellerSessionId();
        if ((fundingId == null) == (sessionId == null)) {
            throw CbaException.badRequest("FUNDING_REQUIRED",
                    "A term deposit is activated with its principal: send exactly one of fundingAccountId or tellerSessionId");
        }
        // Lock both accounts in id order, as transfers do, so two activations can't deadlock.
        if (fundingId != null && fundingId.compareTo(accountId) < 0) lock(fundingId);
        Account deposit = lock(accountId);
        if (fundingId != null && fundingId.compareTo(accountId) > 0) lock(fundingId);

        if (deposit.getStatus() != AccountStatus.APPROVED) {
            throw CbaException.badRequest("INVALID_TRANSITION",
                    "Only APPROVED accounts can be activated (current: " + deposit.getStatus() + ")");
        }
        DepositAccountTerm term = termRepository.findFirstByAccountIdAndStatusIn(accountId, List.of(DepositAccountTerm.Status.PENDING))
                .orElseThrow(() -> CbaException.conflict("INVALID_ACCOUNT_STATE",
                        "Account " + deposit.getAccountNumber() + " has no term waiting to start"));

        LocalDate today = BankTime.today();
        BigDecimal principal = term.getPrincipal();
        Funded funded = fund(deposit, principal, fundingId, sessionId, TransactionType.TERM_DEPOSIT_FUNDING,
                (term.isRecurring() ? "Recurring deposit " : "Term deposit ") + deposit.getAccountNumber()
                        + (term.isRecurring() ? " first instalment" : " funded"), actor);
        String source = funded.source();

        deposit.setStatus(AccountStatus.ACTIVE);
        accountRepository.save(deposit);
        term.setStatus(DepositAccountTerm.Status.ACTIVE);
        term.setStartDate(today);
        term.setMaturityDate(AccountApplicationRules.endOf(today, term.getDepositPeriod(), term.getDepositPeriodType()));
        term.setInterestAccruedThrough(today);
        termRepository.save(term);
        if (term.isRecurring()) recurringDeposits.record(term, principal, today, funded.credit().getId());

        auditLogService.log("ACCOUNT", accountId.toString(), "ACTIVATED", AuditValues.text(AccountStatus.APPROVED.name()),
                AuditValues.of("status", AccountStatus.ACTIVE, "principal", principal, "fundedBy", source,
                        "fundingAccountId", fundingId, "startDate", today, "maturityDate", term.getMaturityDate()));
        eventPublisher.publishEvent(new AccountEvent(this, deposit.getId(), AccountEvent.Type.OPENED));
        log.info("Term deposit {} activated: {} {} until {}", deposit.getAccountNumber(), principal,
                deposit.getCurrencyCode(), term.getMaturityDate());
        return accountService.getAccount(accountId);
    }

    /** An instalment into a recurring deposit: amount (default one instalment) and exactly one source (PR 3e). */
    public record PayInstalmentRequest(BigDecimal amount, UUID fundingAccountId, UUID tellerSessionId) {}

    /**
     * {@code ?command=payInstalment} (PR 3e, R1a): money into a running recurring deposit from the customer's own
     * account or teller cash, as at activation. It settles the oldest unpaid instalment first; more than the schedule
     * still expects is refused ({@code EXCEEDS_SCHEDULE}). A counter deposit or a transfer (standing orders included)
     * into the deposit counts the same way ({@link com.cba.account.AccountService#instalmentTermOrRequireUnlocked}).
     */
    @Transactional
    public AccountResponse payInstalment(UUID accountId, PayInstalmentRequest request, String actor) {
        UUID fundingId = request == null ? null : request.fundingAccountId();
        UUID sessionId = request == null ? null : request.tellerSessionId();
        if ((fundingId == null) == (sessionId == null)) {
            throw CbaException.badRequest("FUNDING_REQUIRED",
                    "An instalment comes from one source: send exactly one of fundingAccountId or tellerSessionId");
        }
        if (fundingId != null && fundingId.compareTo(accountId) < 0) lock(fundingId);
        Account deposit = lock(accountId);
        if (fundingId != null && fundingId.compareTo(accountId) > 0) lock(fundingId);

        if (deposit.getAccountType() != com.cba.account.AccountType.RECURRING_DEPOSIT) {
            throw CbaException.badRequest("NOT_A_RECURRING_DEPOSIT",
                    "Account " + deposit.getAccountNumber() + " is not a recurring deposit");
        }
        if (deposit.getStatus() != AccountStatus.ACTIVE) {
            throw CbaException.conflict("ACCOUNT_NOT_ACTIVE",
                    "Account " + deposit.getAccountNumber() + " is " + deposit.getStatus() + "; it takes no instalments");
        }
        DepositAccountTerm term = termRepository.findFirstByAccountIdAndStatusIn(accountId, List.of(DepositAccountTerm.Status.ACTIVE))
                .filter(DepositAccountTerm::isRecurring)
                .orElseThrow(() -> CbaException.conflict("TERM_NOT_RUNNING",
                        "Account " + deposit.getAccountNumber() + " has no running term"));
        BigDecimal amount = request.amount() == null ? term.getInstalmentAmount() : request.amount();
        if (amount.signum() <= 0) {
            throw CbaException.badRequest("INVALID_AMOUNT", "An instalment amount must be positive");
        }
        recurringDeposits.requireRoom(term, amount);

        LocalDate today = BankTime.today();
        Funded funded = fund(deposit, amount, fundingId, sessionId, TransactionType.RECURRING_DEPOSIT_INSTALMENT,
                "Recurring deposit " + deposit.getAccountNumber() + " instalment", actor);
        recurringDeposits.record(term, amount, today, funded.credit().getId());
        auditLogService.log("ACCOUNT", accountId.toString(), "INSTALMENT_PAID", null,
                AuditValues.of("amount", amount, "paidBy", funded.source(), "fundingAccountId", fundingId,
                        "totalPaidIn", term.getPrincipal(), "by", actor));
        return accountService.getAccount(accountId);
    }

    /** {@code GET /accounts/{id}/term/schedule}: a recurring deposit's instalments, as of today (PR 3e). */
    @Transactional(readOnly = true)
    public RecurringDeposits.Schedule schedule(UUID accountId) {
        Account deposit = accountRepository.findById(accountId).orElseThrow(() -> CbaException.notFound("Account", accountId));
        if (deposit.getAccountType() != com.cba.account.AccountType.RECURRING_DEPOSIT || !deposit.isTermDeposit()) {
            throw CbaException.badRequest("NOT_A_RECURRING_DEPOSIT",
                    "Account " + deposit.getAccountNumber() + " is not a recurring deposit");
        }
        DepositAccountTerm term = termRepository.findFirstByAccountIdOrderByCreatedAtDesc(accountId)
                .orElseThrow(() -> CbaException.notFound("Term of account", accountId));
        LocalDate today = BankTime.today();
        LocalDate on = term.getClosedOn() != null && term.getClosedOn().isBefore(today) ? term.getClosedOn() : today;
        return recurringDeposits.schedule(term, on);
    }

    /** A new maturity instruction for a term deposit (PR 3b). */
    public record MaturityInstructionRequest(DepositAccountTerm.MaturityInstruction maturityInstruction,
                                             UUID maturityTargetAccountId,
                                             /** Optional (deposit open items P1a): left out, the payout stays as it is. */
                                             com.cba.product.InterestPayoutFrequency interestPayout,
                                             UUID interestPayoutAccountId) {
        public MaturityInstructionRequest(DepositAccountTerm.MaturityInstruction maturityInstruction,
                                          UUID maturityTargetAccountId) {
            this(maturityInstruction, maturityTargetAccountId, null, null);
        }
    }

    /**
     * {@code PUT /accounts/{id}/term/maturity-instruction}: the customer changes what happens at maturity. Allowed
     * while the term is pending or running, up to the day before it matures — on the maturity date the CoB run may
     * already be applying the old one ({@code 409 MATURITY_INSTRUCTION_LOCKED}). Same rules as at opening.
     */
    @Transactional
    public AccountResponse changeMaturityInstruction(UUID accountId, MaturityInstructionRequest request, String actor) {
        Account deposit = lock(accountId);
        if (!deposit.isTermDeposit()) {
            throw CbaException.badRequest("NOT_A_TERM_DEPOSIT", "Account " + deposit.getAccountNumber() + " is not a term deposit");
        }
        if (deposit.getStatus() != AccountStatus.SUBMITTED && deposit.getStatus() != AccountStatus.APPROVED
                && deposit.getStatus() != AccountStatus.ACTIVE) {
            // A frozen deposit's instruction is not changed until the freeze is lifted: it could redirect the payout.
            throw CbaException.conflict("ACCOUNT_NOT_ACTIVE",
                    "Account " + deposit.getAccountNumber() + " is " + deposit.getStatus() + "; its maturity instruction can't be changed");
        }
        DepositAccountTerm term = termRepository.findFirstByAccountIdAndStatusIn(accountId,
                        List.of(DepositAccountTerm.Status.PENDING, DepositAccountTerm.Status.ACTIVE))
                .orElseThrow(() -> CbaException.conflict("TERM_NOT_RUNNING",
                        "Account " + deposit.getAccountNumber() + " has no pending or running term"));
        LocalDate today = BankTime.today();
        if (term.getStatus() == DepositAccountTerm.Status.ACTIVE && !today.isBefore(term.getMaturityDate())) {
            throw CbaException.conflict("MATURITY_INSTRUCTION_LOCKED",
                    "The maturity instruction can be changed up to the day before maturity (" + term.getMaturityDate() + ")");
        }
        DepositAccountTerm.MaturityInstruction instruction = request == null ? null : request.maturityInstruction();
        UUID target = request == null ? null : request.maturityTargetAccountId();
        accountService.requireMaturityInstruction(instruction, target, deposit.getCustomer().getId(), deposit.getCurrencyCode(),
                term.isRecurring());
        // The payout is changed only when the request names one (P1a): a client from before P sends neither field.
        com.cba.product.InterestPayoutFrequency payoutRequested = request == null ? null : request.interestPayout();
        UUID payoutAccountRequested = request == null ? null : request.interestPayoutAccountId();
        boolean payoutSent = payoutRequested != null || payoutAccountRequested != null;
        com.cba.product.InterestPayoutFrequency payout = payoutSent
                ? accountService.requireInterestPayout(payoutRequested, payoutAccountRequested,
                        deposit.getCustomer().getId(), deposit.getProduct(), term.isRecurring())
                : term.getInterestPayout();
        UUID payoutAccount = payoutSent
                ? (payout.isPeriodic() ? payoutAccountRequested : null)
                : term.getInterestPayoutAccountId();

        DepositAccountTerm.MaturityInstruction before = term.getMaturityInstruction();
        UUID targetBefore = term.getMaturityTargetAccountId();
        com.cba.product.InterestPayoutFrequency payoutBefore = term.getInterestPayout();
        UUID payoutAccountBefore = term.getInterestPayoutAccountId();
        term.setMaturityInstruction(instruction);
        term.setMaturityTargetAccountId(target);
        term.setInterestPayout(payout);
        term.setInterestPayoutAccountId(payoutAccount);
        termRepository.save(term);
        auditLogService.log("ACCOUNT", accountId.toString(), "MATURITY_INSTRUCTION_CHANGED",
                AuditValues.of("maturityInstruction", before, "maturityTargetAccountId", targetBefore,
                        "interestPayout", payoutBefore, "interestPayoutAccountId", payoutAccountBefore),
                AuditValues.of("maturityInstruction", instruction, "maturityTargetAccountId", target,
                        "interestPayout", payout, "interestPayoutAccountId", payoutAccount, "changedBy", actor));
        return accountService.getAccount(accountId);
    }

    /**
     * Accrues a running term's interest through {@code businessDate} (never past maturity) and posts the difference
     * from what was already accrued. A rerun for the same date posts nothing.
     *
     * @return the amount posted (zero when nothing was due)
     */
    @Transactional
    public BigDecimal accrueThrough(DepositAccountTerm term, LocalDate businessDate) {
        if (term.getStatus() != DepositAccountTerm.Status.ACTIVE) return BigDecimal.ZERO;
        LocalDate through = businessDate.isAfter(term.getMaturityDate()) ? term.getMaturityDate() : businessDate;
        if (!through.isAfter(term.getInterestAccruedThrough())) return BigDecimal.ZERO;

        BigDecimal target = interestFor(term, term.getBookedRate(), through, contributionsOf(term));
        BigDecimal delta = target.subtract(term.getInterestAccrued());
        term.setInterestAccrued(target);
        term.setInterestAccruedThrough(through);
        termRepository.save(term);
        if (delta.signum() != 0) {
            Account account = term.getAccount();
            accountGlPosting.postTermInterestAccrual(account, delta, businessDate,
                    "Term deposit interest accrual " + account.getAccountNumber(),
                    "TDI-" + account.getAccountNumber() + "-" + through);
        }
        return delta;
    }

    /** A recurring deposit's payments, oldest first; empty for a fixed deposit (its principal runs from the start). */
    public List<TermDepositContribution> contributionsOf(DepositAccountTerm term) {
        return term.isRecurring() ? contributionRepository.findByTermIdOrderByPaidOnAscCreatedAtAsc(term.getId()) : List.of();
    }

    /**
     * Interest from the start date to {@code through}: principal × booked rate × days / days in the year, the year
     * from the product's basis. ACTUAL counts each night in the calendar year it starts in, at that year's length,
     * so a leap year's nights earn 1/366.
     */
    static BigDecimal interestFor(DepositAccountTerm term, LocalDate through) {
        return interestFor(term, term.getBookedRate(), through);
    }

    /** As {@link #interestFor(DepositAccountTerm, LocalDate)} at {@code ratePercent} — the penal rate on pre-closure. */
    static BigDecimal interestFor(DepositAccountTerm term, BigDecimal ratePercent, LocalDate through) {
        return interestFor(term, ratePercent, through, List.of());
    }

    /**
     * As above; for a recurring deposit ({@code contributions} not empty, PR 3e R4a) each payment earns from the day
     * it was paid: Σ amount × rate × days since paid / days in the year, each on the same day count. Rounded once, at
     * the end, so the total never drifts with the number of payments.
     */
    static BigDecimal interestFor(DepositAccountTerm term, BigDecimal ratePercent, LocalDate through,
                                  List<TermDepositContribution> contributions) {
        DaysInYearType basis = term.getAccount().getProduct().getDaysInYearType();
        if (contributions.isEmpty()) {
            return DayCount.interest(term.getPrincipal(), ratePercent, term.getStartDate(), through, basis)
                    .setScale(4, RoundingMode.HALF_UP);
        }
        BigDecimal total = BigDecimal.ZERO;
        for (TermDepositContribution c : contributions) {
            if (c.getPaidOn().isBefore(through)) {
                total = total.add(DayCount.interest(c.getAmount(), ratePercent, c.getPaidOn(), through, basis));
            }
        }
        return total.setScale(4, RoundingMode.HALF_UP);
    }

    private Account lock(UUID id) {
        return accountRepository.findByIdWithLock(id).orElseThrow(() -> CbaException.notFound("Account", id));
    }

    /** The credit on the deposit and the source it came from ("ACCOUNT" or "CASH"). */
    private record Funded(Transaction credit, String source) {}

    /**
     * Moves {@code amount} into the (locked) deposit from the customer's own account or teller cash, with its journal:
     * activation (3a) and recurring instalments (3e). The caller has locked the accounts and checked the deposit.
     */
    private Funded fund(Account deposit, BigDecimal amount, UUID fundingId, UUID sessionId, TransactionType type,
                        String description, String actor) {
        LocalDate today = BankTime.today();
        String reference = referenceNumbers.next(ReferenceKind.TRANSACTION);
        BigDecimal depositBefore = deposit.getBalance();
        if (fundingId != null) {
            Account funding = accountRepository.findById(fundingId).orElseThrow(() -> CbaException.notFound("Account", fundingId));
            if (funding.getId().equals(deposit.getId())
                    || !funding.getCustomer().getId().equals(deposit.getCustomer().getId())) {
                throw CbaException.badRequest("FUNDING_ACCOUNT_NOT_OWN",
                        "A term deposit is funded from another account of the same customer");
            }
            if (!funding.getCurrencyCode().equals(deposit.getCurrencyCode())) {
                throw CbaException.badRequest("CURRENCY_MISMATCH",
                        "The funding account is in " + funding.getCurrencyCode() + "; the deposit is in " + deposit.getCurrencyCode());
            }
            // The withdrawal rules apply to the source: status, lock-in, its own term, holds, floor.
            AccountService.BalanceChange debit = accountService.debitForSubledger(fundingId, amount, type,
                    "To term deposit " + deposit.getAccountNumber(), reference, actor);
            Transaction credit = credit(deposit, amount, type, "From " + funding.getAccountNumber(), reference, actor);
            accountGlPosting.postTermDepositFunding(debit.account(), debit.before(), deposit, depositBefore, today,
                    description, reference);
            return new Funded(credit, "ACCOUNT");
        }
        tellerService.recordTermDepositCash(sessionId, amount, deposit, description);
        Transaction credit = credit(deposit, amount, type, "Teller cash", reference, actor);
        accountGlPosting.postCashMovement(deposit, depositBefore, today, description, reference);
        return new Funded(credit, "CASH");
    }

    private Transaction credit(Account deposit, BigDecimal amount, TransactionType type, String description,
                               String reference, String actor) {
        deposit.credit(amount);
        accountRepository.save(deposit);
        return transactionRepository.save(Transaction.of(deposit, type, amount,
                deposit.getBalance(), description, reference, actor));
    }
}
