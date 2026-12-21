package com.cba.account.term;

import com.cba.account.Account;
import com.cba.account.AccountRepository;
import com.cba.account.AccountService;
import com.cba.account.AccountStatus;
import com.cba.account.interest.WithholdingTax;
import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A term deposit's interest paid out monthly or quarterly (deposit open items P, plan
 * {@code docs/plans/2026-12-21-deposit-open-items.md}, P1a–P2a). On each payout date (see {@link PayoutDates}) the
 * interest accrued and not yet paid — in whole minor units; the fraction waits for the next — goes from Interest
 * Payable to the deposit's payout account (DR 2003 / CR it) and withholding tax is taken there (DR it / CR 2600,
 * Deduction of Tax at Source (Withholding) Regulations 2024: deducted when interest is paid). The expense was recorded
 * day by day (IFRS 9 §4.2.1), so a payout touches no profit or loss. The deposit's balance stays its principal.
 *
 * <p>When the interest can't be paid — the deposit frozen, a lien on it, the payout account closed, frozen or no
 * longer the customer's — it stays accrued and goes with the next payout or at maturity; the audit entry says why.
 * Either way the payout date is handled, so a rerun does nothing.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class TermInterestPayoutService {

    private final AccountRepository accountRepository;
    private final DepositAccountTermRepository termRepository;
    private final AccountService accountService;
    private final TermDepositService termDepositService;
    private final TermPayouts payouts;
    private final AuditLogService auditLogService;
    private final EntityManager entityManager;

    /** What one payout did: paid (interest, tax), kept accrued (fallbackReason), or nothing due (not handled). */
    public record Outcome(UUID termId, LocalDate payoutDate, BigDecimal interest, BigDecimal withholdingTax,
                          String fallbackReason) {
        static Outcome skipped(UUID termId) {
            return new Outcome(termId, null, BigDecimal.ZERO, BigDecimal.ZERO, null);
        }

        public boolean handled() {
            return payoutDate != null;
        }
    }

    /** Running terms that pay interest periodically: the nightly payout step's candidates. */
    @Transactional(readOnly = true)
    public List<UUID> periodicTermIds() {
        return termRepository.findIdsPayingPeriodically();
    }

    /** Settles the payout due on {@code businessDate}, if any, in its own transaction. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Outcome payDue(UUID termId, LocalDate businessDate) {
        DepositAccountTerm term = termRepository.findById(termId)
                .orElseThrow(() -> CbaException.notFound("Term", termId));
        UUID depositId = term.getAccount().getId();
        UUID payoutAccountId = term.getInterestPayoutAccountId();
        // Lock both accounts, lower id first as transfers do, so a payout and a transfer can't deadlock.
        Account deposit;
        Account payoutAccount = null;
        if (payoutAccountId != null && payoutAccountId.compareTo(depositId) < 0) {
            payoutAccount = accountRepository.findByIdWithLock(payoutAccountId).orElse(null);
            deposit = lock(depositId);
        } else {
            deposit = lock(depositId);
            if (payoutAccountId != null) payoutAccount = accountRepository.findByIdWithLock(payoutAccountId).orElse(null);
        }
        // Read the term again under the locks: another run may have paid it, or the customer changed the payout.
        entityManager.refresh(term);
        if (term.getStatus() != DepositAccountTerm.Status.ACTIVE
                || !java.util.Objects.equals(term.getInterestPayoutAccountId(), payoutAccountId)) {
            return Outcome.skipped(termId);
        }
        LocalDate due = PayoutDates.dueOn(term, businessDate);
        if (due == null) return Outcome.skipped(termId);

        termDepositService.accrueThrough(term, businessDate);
        BigDecimal interest = term.interestOwed().setScale(WithholdingTax.minorDigits(deposit), RoundingMode.DOWN);
        String refusal = refusal(deposit, payoutAccount);
        BigDecimal paid = BigDecimal.ZERO;
        BigDecimal tax = BigDecimal.ZERO;
        if (refusal == null && interest.signum() > 0) {
            tax = payouts.payInterestTo(deposit, payoutAccount, interest, businessDate, due.toString());
            paid = interest;
            term.setInterestPaid(term.getInterestPaid().add(paid));
            term.setInterestTaxWithheld(term.getInterestTaxWithheld().add(tax));
        }
        term.setInterestPaidThrough(due);
        termRepository.save(term);

        auditLogService.log("ACCOUNT", depositId.toString(), "TERM_INTEREST_PAID_OUT", null, AuditValues.builder()
                .put("termId", term.getId())
                .put("payoutDate", due)
                .put("interestPayout", term.getInterestPayout())
                .put("interest", paid)
                .put("withholdingTax", tax)
                .put("payoutAccountId", payoutAccountId)
                .put("fallbackReason", refusal)
                .put("interestOwed", term.interestOwed())
                .build());
        if (refusal != null) {
            log.warn("Term deposit {} payout of {}: {} {} kept accrued ({})", deposit.getAccountNumber(), due,
                    interest, deposit.getCurrencyCode(), refusal);
        }
        return new Outcome(termId, due, paid, tax, refusal);
    }

    /** Why the interest can't be paid to the payout account now, or null when it can. */
    private String refusal(Account deposit, Account payoutAccount) {
        // A frozen deposit (e.g. a court order) releases nothing until a person lifts the freeze.
        if (deposit.getStatus() != AccountStatus.ACTIVE) return "ACCOUNT_NOT_ACTIVE";
        if (accountService.activeHolds(deposit.getId()).signum() > 0) return "ACCOUNT_HAS_ACTIVE_HOLDS";
        if (payoutAccount == null) return "INVALID_PAYOUT_ACCOUNT";
        String target = payouts.targetRefusal(deposit, payoutAccount.getId());
        if ("INVALID_MATURITY_TARGET".equals(target)) return "INVALID_PAYOUT_ACCOUNT";
        if ("MATURITY_TARGET_NOT_ACTIVE".equals(target)) return "PAYOUT_ACCOUNT_NOT_ACTIVE";
        return target;
    }

    private Account lock(UUID id) {
        return accountRepository.findByIdWithLock(id).orElseThrow(() -> CbaException.notFound("Account", id));
    }
}
