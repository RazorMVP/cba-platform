package com.cba.account.term;

import com.cba.account.Account;
import com.cba.account.AccountGlPosting;
import com.cba.account.AccountRepository;
import com.cba.account.AccountService;
import com.cba.account.AccountStatus;
import com.cba.account.Transaction;
import com.cba.account.TransactionRepository;
import com.cba.account.TransactionType;
import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import com.cba.common.reference.ReferenceKind;
import com.cba.common.reference.ReferenceNumbers;
import com.cba.deposit.AccountApplicationRules;
import com.cba.product.DepositProduct;
import com.cba.system.GlobalConfigurationRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Currency;
import java.util.UUID;

/**
 * A term deposit on its maturity date (GL posting PR 3b, plan {@code docs/plans/2026-12-21-gl-pr3-term-deposits.md}).
 * <ol>
 *   <li>Interest accrues to the maturity date, then the term is MATURED — the account is no longer locked.</li>
 *   <li>The accrued interest is paid to the account: DR 2003 Interest Payable / CR the deposit (D2a). The expense was
 *       recorded day by day (IFRS 9 §4.2.1), so the payout touches no profit or loss.</li>
 *   <li>Withholding tax is taken from it: DR the deposit / CR 2600 (D4a) — deducted when interest is paid, not as it
 *       accrues; rate from {@code withholding-tax-on-deposit-interest}; none for an exempt customer.</li>
 *   <li>The maturity instruction is applied (D1a): HOLD leaves the money in the account; TRANSFER_TO_SAVINGS moves it
 *       all to the target and closes the account; RENEW_PRINCIPAL starts a new term with the principal and sends the
 *       net interest to the target; RENEW_PRINCIPAL_AND_INTEREST starts a new term with both. A renewal books the
 *       product's rate on the maturity date.</li>
 * </ol>
 * An instruction that can't be carried out — a deposit that isn't ACTIVE (frozen, dormant), a lien on the deposit, a target that can't take money, a product that
 * is inactive or no longer offers the amount or term — leaves the money held instead (HOLD), and the audit entry
 * says why; the customer's money is never left half-moved. One deposit per call, in its own transaction; a term
 * that isn't ACTIVE and due is skipped, so a rerun does nothing.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class TermMaturityService {

    static final String WITHHOLDING_TAX_CONFIG = "withholding-tax-on-deposit-interest";
    private static final String ACTOR = "system";

    private final AccountRepository accountRepository;
    private final DepositAccountTermRepository termRepository;
    private final AccountService accountService;
    private final TermDepositService termDepositService;
    private final AccountGlPosting accountGlPosting;
    private final TransactionRepository transactionRepository;
    private final ReferenceNumbers referenceNumbers;
    private final GlobalConfigurationRepository globalConfigRepository;
    private final AuditLogService auditLogService;
    private final EntityManager entityManager;

    /** What happened to one deposit: the instruction applied, and why it fell back to HOLD (null when it didn't). */
    public record Outcome(UUID termId, boolean matured, DepositAccountTerm.MaturityInstruction applied,
                          String fallbackReason, BigDecimal interest, BigDecimal withholdingTax) {
        static Outcome skipped(UUID termId) {
            return new Outcome(termId, false, null, null, BigDecimal.ZERO, BigDecimal.ZERO);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Outcome mature(UUID termId, LocalDate businessDate) {
        DepositAccountTerm term = termRepository.findById(termId)
                .orElseThrow(() -> CbaException.notFound("Term", termId));
        Account deposit = accountRepository.findByIdWithLock(term.getAccount().getId())
                .orElseThrow(() -> CbaException.notFound("Account", term.getAccount().getId()));
        // Read the term again under the account lock: another run may have matured it since it was loaded.
        entityManager.refresh(term);
        if (term.getStatus() != DepositAccountTerm.Status.ACTIVE || term.getMaturityDate().isAfter(businessDate)) {
            return Outcome.skipped(termId);
        }

        termDepositService.accrueThrough(term, businessDate);
        term.setStatus(DepositAccountTerm.Status.MATURED);
        termRepository.saveAndFlush(term);

        String number = deposit.getAccountNumber();
        BigDecimal interest = term.getInterestAccrued();
        if (interest.signum() > 0) {
            BigDecimal before = deposit.getBalance();
            String reference = "TDP-" + number + "-" + term.getMaturityDate();
            change(deposit, interest, TransactionType.TERM_INTEREST_CREDIT, "Term deposit interest", reference);
            accountGlPosting.postTermInterestPayout(deposit, before, businessDate,
                    "Term deposit " + number + " interest paid at maturity", reference);
        }
        BigDecimal tax = withholdingTax(deposit, interest);
        if (tax.signum() > 0) {
            BigDecimal before = deposit.getBalance();
            String reference = "WHT-" + number + "-" + term.getMaturityDate();
            change(deposit, tax.negate(), TransactionType.WITHHOLDING_TAX, "Withholding tax on interest", reference);
            accountGlPosting.postWithholdingTax(deposit, before, businessDate,
                    "Withholding tax on term deposit " + number + " interest", reference);
        }
        BigDecimal netInterest = interest.subtract(tax);

        DepositAccountTerm.MaturityInstruction instruction = term.getMaturityInstruction();
        String refusal = refusal(term, deposit, netInterest);
        DepositAccountTerm.MaturityInstruction applied =
                refusal == null ? instruction : DepositAccountTerm.MaturityInstruction.HOLD;
        DepositAccountTerm renewed = null;
        switch (applied) {
            case HOLD -> { }
            case TRANSFER_TO_SAVINGS -> {
                payOut(deposit, term.getMaturityTargetAccountId(), deposit.getBalance(), businessDate);
                deposit.setStatus(AccountStatus.CLOSED);
                deposit.setClosedDate(businessDate);
                accountRepository.save(deposit);
            }
            case RENEW_PRINCIPAL -> {
                if (netInterest.signum() > 0) {
                    payOut(deposit, term.getMaturityTargetAccountId(), netInterest, businessDate);
                }
                renewed = renew(term, term.getPrincipal(), businessDate);
            }
            case RENEW_PRINCIPAL_AND_INTEREST -> renewed = renew(term, term.getPrincipal().add(netInterest), businessDate);
        }

        auditLogService.log("ACCOUNT", deposit.getId().toString(), "TERM_MATURED", null, AuditValues.builder()
                .put("termId", term.getId())
                .put("maturityDate", term.getMaturityDate())
                .put("interest", interest)
                .put("withholdingTax", tax)
                .put("instruction", instruction)
                .put("applied", applied)
                .put("fallbackReason", refusal)
                .put("renewedTermId", renewed == null ? null : renewed.getId())
                .put("accountStatus", deposit.getStatus())
                .build());
        if (refusal != null) {
            log.warn("Term deposit {} matured on {}: {} not applied ({}), money held", number, businessDate,
                    instruction, refusal);
        }
        return new Outcome(termId, true, applied, refusal, interest, tax);
    }

    /** Why the instruction can't be carried out, or null when it can. Checked before any money leaves. */
    private String refusal(DepositAccountTerm term, Account deposit, BigDecimal netInterest) {
        DepositAccountTerm.MaturityInstruction instruction = term.getMaturityInstruction();
        if (instruction == DepositAccountTerm.MaturityInstruction.HOLD) return null;
        // A frozen or dormant deposit is matured and paid its interest, but nothing leaves it and its status is never
        // overwritten: a freeze (e.g. a court order) is lifted by a person, not by the maturity run.
        if (deposit.getStatus() != AccountStatus.ACTIVE) return "ACCOUNT_NOT_ACTIVE";
        boolean paysOut = instruction == DepositAccountTerm.MaturityInstruction.TRANSFER_TO_SAVINGS
                || (instruction == DepositAccountTerm.MaturityInstruction.RENEW_PRINCIPAL && netInterest.signum() > 0);
        if (paysOut) {
            if (term.getMaturityTargetAccountId() == null) return "MATURITY_TARGET_REQUIRED";
            if (accountService.activeHolds(deposit.getId()).signum() > 0) return "ACCOUNT_HAS_ACTIVE_HOLDS";
            String target = targetRefusal(deposit, term.getMaturityTargetAccountId());
            if (target != null) return target;
        }
        return switch (instruction) {
            case RENEW_PRINCIPAL -> renewalRefusal(term, deposit.getProduct(), term.getPrincipal());
            case RENEW_PRINCIPAL_AND_INTEREST ->
                    renewalRefusal(term, deposit.getProduct(), term.getPrincipal().add(netInterest));
            default -> null;
        };
    }

    private String targetRefusal(Account deposit, UUID targetId) {
        Account target = accountRepository.findById(targetId).orElse(null);
        if (target == null
                || !target.getCustomer().getId().equals(deposit.getCustomer().getId())
                || !target.getCurrencyCode().equals(deposit.getCurrencyCode())
                || target.isTermDeposit()) {
            return "INVALID_MATURITY_TARGET";
        }
        if (target.getStatus() != AccountStatus.ACTIVE) return "MATURITY_TARGET_NOT_ACTIVE";
        return null;
    }

    /** A renewal is a new deposit on the product's terms today: the product must still offer it. */
    private static String renewalRefusal(DepositAccountTerm term, DepositProduct product, BigDecimal principal) {
        if (!product.isActive()) return "PRODUCT_INACTIVE";
        try {
            AccountApplicationRules.requireAmountWithin(principal, product.getMinDepositAmount(),
                    product.getMaxDepositAmount(), "principal");
            AccountApplicationRules.requireTermWithin(term.getMaturityDate(), term.getDepositPeriod(),
                    term.getDepositPeriodType(),
                    product.getMinDepositTerm() == null ? 0 : product.getMinDepositTerm(),
                    product.getMinDepositTermType(), product.getMaxDepositTerm(), product.getMaxDepositTermType());
        } catch (CbaException e) {
            return e.getErrorCode();
        }
        return null;
    }

    /** Moves {@code amount} from the matured deposit to its target; one journal, tagged with the deposit. */
    private void payOut(Account deposit, UUID targetId, BigDecimal amount, LocalDate date) {
        String reference = referenceNumbers.next(ReferenceKind.TRANSACTION);
        BigDecimal depositBefore = deposit.getBalance();
        change(deposit, amount.negate(), TransactionType.MATURITY_TRANSFER, "Matured term deposit paid out", reference);
        AccountService.BalanceChange credit = accountService.creditForSubledger(targetId, amount,
                TransactionType.MATURITY_TRANSFER, "Matured term deposit " + deposit.getAccountNumber(), reference, ACTOR);
        accountGlPosting.postMaturityTransfer(deposit, depositBefore, credit.account(), credit.before(), date,
                "Term deposit " + deposit.getAccountNumber() + " paid out at maturity", reference);
    }

    /** The next term on the same account: same period, the product's rate on the maturity date (D1a). */
    private DepositAccountTerm renew(DepositAccountTerm old, BigDecimal principal, LocalDate businessDate) {
        old.setStatus(DepositAccountTerm.Status.RENEWED);
        termRepository.saveAndFlush(old);
        DepositProduct product = old.getAccount().getProduct();
        LocalDate start = old.getMaturityDate();
        DepositAccountTerm next = new DepositAccountTerm();
        next.setAccount(old.getAccount());
        next.setPrincipal(principal);
        next.setBookedRate(product.getInterestRate() == null ? BigDecimal.ZERO : product.getInterestRate());
        next.setDepositPeriod(old.getDepositPeriod());
        next.setDepositPeriodType(old.getDepositPeriodType());
        next.setStartDate(start);
        next.setMaturityDate(AccountApplicationRules.endOf(start, old.getDepositPeriod(), old.getDepositPeriodType()));
        next.setMaturityInstruction(old.getMaturityInstruction());
        next.setMaturityTargetAccountId(old.getMaturityTargetAccountId());
        next.setInterestAccrued(BigDecimal.ZERO);
        next.setInterestAccruedThrough(start);
        next.setStatus(DepositAccountTerm.Status.ACTIVE);
        next.setRenewalCount(old.getRenewalCount() + 1);
        DepositAccountTerm saved = termRepository.saveAndFlush(next);
        if (businessDate.isAfter(start)) {
            termDepositService.accrueThrough(saved, businessDate);
        }
        return saved;
    }

    /** Withholding tax on {@code interest}, in the currency's minor units; zero when exempt or switched off. */
    BigDecimal withholdingTax(Account deposit, BigDecimal interest) {
        if (interest.signum() <= 0 || deposit.getCustomer().isWithholdingTaxExempt()) return BigDecimal.ZERO;
        long percent = globalConfigRepository.findByName(WITHHOLDING_TAX_CONFIG)
                .filter(c -> c.isEnabled() && c.getNumericValue() != null)
                .map(com.cba.system.GlobalConfiguration::getNumericValue)
                .orElse(0L);
        if (percent <= 0) return BigDecimal.ZERO;
        int digits = Math.max(0, Currency.getInstance(deposit.getCurrencyCode()).getDefaultFractionDigits());
        return interest.multiply(BigDecimal.valueOf(percent))
                .divide(BigDecimal.valueOf(100), digits, RoundingMode.HALF_UP);
    }

    /** A change to the matured deposit's own balance (positive = credit), with its customer transaction. */
    private void change(Account deposit, BigDecimal signedAmount, TransactionType type, String description,
                        String reference) {
        if (signedAmount.signum() >= 0) {
            deposit.credit(signedAmount);
        } else {
            deposit.debit(signedAmount.negate(), deposit.getBalance());
        }
        accountRepository.save(deposit);
        transactionRepository.save(Transaction.of(deposit, type, signedAmount.abs(), deposit.getBalance(),
                description, reference, ACTOR));
    }
}
