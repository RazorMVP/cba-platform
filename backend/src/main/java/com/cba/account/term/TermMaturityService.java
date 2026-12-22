package com.cba.account.term;

import com.cba.account.Account;
import com.cba.account.AccountRepository;
import com.cba.account.AccountService;
import com.cba.account.AccountStatus;
import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import com.cba.deposit.AccountApplicationRules;
import com.cba.product.DepositProduct;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A term deposit on its maturity date (GL posting PR 3b, plan {@code docs/plans/2026-12-21-gl-pr3-term-deposits.md}).
 * <ol>
 *   <li>Interest accrues to the maturity date, then the term is MATURED — the account is no longer locked.</li>
 *   <li>The accrued interest is paid to the account: DR 2003 Interest Payable / CR the deposit (D2a). The expense was
 *       recorded day by day (IFRS 9 §4.2.1), so the payout touches no profit or loss. A deposit that paid its interest
 *       out monthly or quarterly (deposit open items P) gets only what is still owed.</li>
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

    private final AccountRepository accountRepository;
    private final DepositAccountTermRepository termRepository;
    private final AccountService accountService;
    private final TermDepositService termDepositService;
    private final TermPayouts payouts;
    private final AuditLogService auditLogService;
    private final EntityManager entityManager;
    private final com.cba.product.RateChartService rateCharts;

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
        term.setClosedOn(term.getMaturityDate());
        term.setPaidRate(term.getBookedRate());
        termRepository.saveAndFlush(term);

        String number = deposit.getAccountNumber();
        // What is still owed: a deposit paid out monthly or quarterly (deposit open items P) has had the rest already.
        BigDecimal interest = term.interestOwed();
        BigDecimal tax = payouts.payInterest(deposit, interest, businessDate, String.valueOf(term.getMaturityDate()),
                "at maturity");
        BigDecimal netInterest = interest.subtract(tax);

        DepositAccountTerm.MaturityInstruction instruction = term.getMaturityInstruction();
        String refusal = refusal(term, deposit, netInterest);
        DepositAccountTerm.MaturityInstruction applied =
                refusal == null ? instruction : DepositAccountTerm.MaturityInstruction.HOLD;
        DepositAccountTerm renewed = null;
        switch (applied) {
            case HOLD -> { }
            case TRANSFER_TO_SAVINGS -> {
                payouts.payOut(deposit, term.getMaturityTargetAccountId(), deposit.getBalance(), businessDate, "at maturity");
                deposit.setStatus(AccountStatus.CLOSED);
                deposit.setClosedDate(businessDate);
                accountRepository.save(deposit);
            }
            case RENEW_PRINCIPAL -> {
                if (netInterest.signum() > 0) {
                    payouts.payOut(deposit, term.getMaturityTargetAccountId(), netInterest, businessDate, "at maturity");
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
                .put("interestPaidBefore", term.getInterestPaid())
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
            String target = payouts.targetRefusal(deposit, term.getMaturityTargetAccountId());
            if (target != null) return target;
        }
        return switch (instruction) {
            case RENEW_PRINCIPAL -> renewalRefusal(term, deposit.getProduct(), term.getPrincipal());
            case RENEW_PRINCIPAL_AND_INTEREST ->
                    renewalRefusal(term, deposit.getProduct(), term.getPrincipal().add(netInterest));
            default -> null;
        };
    }

    /**
     * A renewal is a new deposit on the product's terms on the maturity date: the product must still offer it, and
     * its rate chart in force that day must have a band for it (deposit open items R).
     */
    private String renewalRefusal(DepositAccountTerm term, DepositProduct product, BigDecimal principal) {
        // Refused at opening and on change (PR 3e, R5a); kept here so a recurring deposit can never renew.
        if (term.isRecurring()) return "MATURITY_INSTRUCTION_NOT_ALLOWED";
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
        return rateCharts.refusal(product, principal, term.getDepositPeriod(), term.getDepositPeriodType(),
                term.getMaturityDate()) == null ? null : "RATE_NOT_AVAILABLE";
    }

    /**
     * The next term on the same account: same period, the rate the product gives on the maturity date (D1a) — from
     * its rate chart in force that day, else its rate (deposit open items R).
     */
    private DepositAccountTerm renew(DepositAccountTerm old, BigDecimal principal, LocalDate businessDate) {
        old.setStatus(DepositAccountTerm.Status.RENEWED);
        termRepository.saveAndFlush(old);
        DepositProduct product = old.getAccount().getProduct();
        LocalDate start = old.getMaturityDate();
        DepositAccountTerm next = new DepositAccountTerm();
        next.setAccount(old.getAccount());
        next.setPrincipal(principal);
        com.cba.product.RateChartService.BookedRate rate = rateCharts.rateFor(product, principal,
                old.getDepositPeriod(), old.getDepositPeriodType(), start);
        next.setBookedRate(rate.rate());
        next.setRateChartId(rate.rateChartId());
        next.setDepositPeriod(old.getDepositPeriod());
        next.setDepositPeriodType(old.getDepositPeriodType());
        next.setStartDate(start);
        next.setMaturityDate(AccountApplicationRules.endOf(start, old.getDepositPeriod(), old.getDepositPeriodType()));
        next.setMaturityInstruction(old.getMaturityInstruction());
        next.setMaturityTargetAccountId(old.getMaturityTargetAccountId());
        // The payout choice carries over while the product still offers it; otherwise the new term pays at maturity.
        boolean payoutOffered = product.getAllowedInterestPayouts().contains(old.getInterestPayout());
        next.setInterestPayout(payoutOffered ? old.getInterestPayout() : com.cba.product.InterestPayoutFrequency.AT_MATURITY);
        next.setInterestPayoutAccountId(payoutOffered ? old.getInterestPayoutAccountId() : null);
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
}
