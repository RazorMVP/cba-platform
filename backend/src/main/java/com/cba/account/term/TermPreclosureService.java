package com.cba.account.term;

import com.cba.account.Account;
import com.cba.account.AccountGlPosting;
import com.cba.account.AccountRepository;
import com.cba.account.AccountService;
import com.cba.account.AccountStatus;
import com.cba.account.dto.AccountResponse;
import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.audit.DecisionReasonService;
import com.cba.common.exception.CbaException;
import com.cba.common.time.BankTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/**
 * Closing a term deposit before maturity (GL posting PR 3c, plan {@code docs/plans/2026-12-21-gl-pr3-term-deposits.md},
 * D3a). The customer exercises a right the contract gives them, so the interest is re-estimated, not modified
 * (IFRS 9 B5.4.6): for the days actually held it is paid at the <b>penal rate</b> — the booked rate less the product's
 * {@code preClosureRateReduction}, floored at 0. What was accrued above that is reversed (DR 2003 / CR 5002 — the
 * adjustment goes to profit or loss), the penal interest is paid (DR 2003 / CR deposit), withholding tax is taken
 * on it (2600, D4a), and the principal is always paid in full. The money goes to a target account (the deposit is
 * closed) or stays in the deposit, unlocked.
 *
 * <p>A deposit that paid interest out monthly or quarterly (deposit open items P) gets only the penal interest not yet
 * paid; if more was paid out than the penal amount, the excess is taken back from the deposit (DR it / CR 2003) and
 * the withholding tax on it given back (DR 2600 / CR it) — P3a, the one case where the payout is below the principal:
 * the customer received that interest already.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class TermPreclosureService {

    private final AccountRepository accountRepository;
    private final DepositAccountTermRepository termRepository;
    private final AccountService accountService;
    private final TermDepositService termDepositService;
    private final TermPayouts payouts;
    private final AccountGlPosting accountGlPosting;
    private final DecisionReasonService decisionReasonService;
    private final AuditLogService auditLogService;

    /**
     * What closing the deposit on {@code date} would pay. {@code interestPaid} is the interest for the days held at the
     * penal rate; a deposit that paid interest out monthly or quarterly (deposit open items P) has had
     * {@code interestAlreadyPaid} of it, so it gets the rest now — or, when more was paid out than the penal amount,
     * {@code interestRecovered} is taken back and the withholding tax on it ({@code withholdingTaxRefunded}) given
     * back (P3a). {@code withholdingTax} is the tax on what is paid now.
     */
    public record PreclosureQuote(LocalDate date, long daysHeld, BigDecimal principal, BigDecimal bookedRate,
                                  BigDecimal penalRate, BigDecimal interestAtBookedRate, BigDecimal interestPaid,
                                  BigDecimal reversal, BigDecimal withholdingTax, BigDecimal payout,
                                  BigDecimal interestAlreadyPaid, BigDecimal interestRecovered,
                                  BigDecimal withholdingTaxRefunded) {

        /** The penal interest still to pay now: what the days held earned, less what was already paid out. */
        public BigDecimal interestPayableNow() {
            return interestPaid.subtract(interestAlreadyPaid).max(BigDecimal.ZERO);
        }
    }

    /** {@code ?command=prematureClose}: where the money goes (null = stays in the deposit) and why. */
    public record PrecloseRequest(UUID targetAccountId, String reason) {}

    /**
     * {@code GET /accounts/{id}/term/preclosure-quote?date=}: what pre-closure on {@code date} (default today) pays.
     * The date must fall within the term, before maturity. Nothing is posted.
     */
    @Transactional(readOnly = true)
    public PreclosureQuote quote(UUID accountId, LocalDate date) {
        Account deposit = accountRepository.findById(accountId).orElseThrow(() -> CbaException.notFound("Account", accountId));
        DepositAccountTerm term = runningTerm(deposit);
        LocalDate on = date == null ? BankTime.today() : date;
        if (on.isBefore(term.getStartDate()) || !on.isBefore(term.getMaturityDate())) {
            throw CbaException.badRequest("PRECLOSURE_DATE_INVALID", "A pre-closure date must be on or after the start ("
                    + term.getStartDate() + ") and before maturity (" + term.getMaturityDate() + ")");
        }
        return quoteFor(deposit, term, on);
    }

    /**
     * {@code POST /accounts/{id}?command=prematureClose}: closes the term today. Refused while the product's lock-in
     * runs ({@code ACCOUNT_IN_LOCKIN_PERIOD}), while a hold (lien) is on the deposit ({@code ACCOUNT_HAS_ACTIVE_HOLDS}),
     * on a deposit that isn't ACTIVE (frozen, dormant), and on or after the maturity date (the CoB run matures it).
     */
    @Transactional
    public AccountResponse preclose(UUID accountId, PrecloseRequest request, String actor) {
        Account deposit = accountRepository.findByIdWithLock(accountId)
                .orElseThrow(() -> CbaException.notFound("Account", accountId));
        DepositAccountTerm term = runningTerm(deposit);
        LocalDate today = BankTime.today();
        String reason = request == null ? null : request.reason();
        UUID targetId = request == null ? null : request.targetAccountId();
        if (reason == null || reason.isBlank()) {
            throw CbaException.badRequest("REASON_REQUIRED", "A reason is required to close a term deposit early");
        }
        if (deposit.getStatus() != AccountStatus.ACTIVE) {
            throw CbaException.conflict("ACCOUNT_NOT_ACTIVE",
                    "Account " + deposit.getAccountNumber() + " is " + deposit.getStatus() + "; it can't be closed early");
        }
        if (!today.isBefore(term.getMaturityDate())) {
            throw CbaException.conflict("TERM_MATURED",
                    "The term reached its maturity date (" + term.getMaturityDate() + "); it matures in the close of business");
        }
        LocalDate lockin = accountService.lockinEnds(deposit);
        if (lockin != null) {
            throw CbaException.badRequest("ACCOUNT_IN_LOCKIN_PERIOD", "The product's lock-in runs until " + lockin);
        }
        if (accountService.activeHolds(accountId).signum() > 0) {
            throw CbaException.badRequest("ACCOUNT_HAS_ACTIVE_HOLDS", "A hold (lien) is on the deposit; release it first");
        }
        if (targetId != null) {
            String refusal = payouts.targetRefusal(deposit, targetId);
            if (refusal != null) {
                throw CbaException.badRequest(refusal, "The payout account must be another active account of the same "
                        + "customer, in " + deposit.getCurrencyCode() + ", that is not a term deposit");
            }
        }

        termDepositService.accrueThrough(term, today);
        PreclosureQuote quote = quoteFor(deposit, term, today);
        String number = deposit.getAccountNumber();
        String tag = "PC" + today;
        if (quote.reversal().signum() > 0) {
            // IFRS 9 B5.4.6: the interest above the penal rate is no longer owed — the over-accrual comes back.
            accountGlPosting.postTermInterestAccrual(deposit, quote.reversal().negate(), today,
                    "Term deposit " + number + " pre-closure: interest above the penal rate reversed", "TDR-" + number + "-" + tag);
        }
        term.setInterestAccrued(quote.interestPaid());
        term.setStatus(DepositAccountTerm.Status.PRE_CLOSED);
        term.setClosedOn(today);
        term.setPaidRate(quote.penalRate());
        termRepository.saveAndFlush(term);

        BigDecimal tax = payouts.payInterest(deposit, quote.interestPayableNow(), today, tag, "on pre-closure");
        // P3a: interest paid out above the penal amount comes back, with the tax taken on it. The one case where the
        // deposit can end below its principal — the customer had that money already.
        payouts.recoverInterest(deposit, quote.interestRecovered(), quote.withholdingTaxRefunded(), today, tag);
        term.setInterestPaid(quote.interestPaid());
        term.setInterestTaxWithheld(term.getInterestTaxWithheld().add(tax).subtract(quote.withholdingTaxRefunded()));
        termRepository.save(term);
        if (targetId != null) {
            payouts.payOut(deposit, targetId, deposit.getBalance(), today, "on pre-closure");
            deposit.setStatus(AccountStatus.CLOSED);
            deposit.setClosedDate(today);
            accountRepository.save(deposit);
        }

        UUID reasonId = decisionReasonService.record("ACCOUNT", accountId.toString(), "TERM_PRECLOSED", reason);
        auditLogService.log("ACCOUNT", accountId.toString(), "TERM_PRECLOSED", null, AuditValues.builder()
                .put("termId", term.getId())
                .put("closedOn", today)
                .put("bookedRate", term.getBookedRate())
                .put("penalRate", quote.penalRate())
                .put("interestAtBookedRate", quote.interestAtBookedRate())
                .put("interestPaid", quote.interestPaid())
                .put("reversal", quote.reversal())
                .put("withholdingTax", tax)
                .put("interestAlreadyPaid", quote.interestAlreadyPaid())
                .put("interestRecovered", quote.interestRecovered())
                .put("withholdingTaxRefunded", quote.withholdingTaxRefunded())
                .put("targetAccountId", targetId)
                .put("accountStatus", deposit.getStatus())
                .put("reasonId", reasonId)
                .put("by", actor)
                .build());
        log.info("Term deposit {} pre-closed on {}: interest {} at {} % (booked {} %), {} reversed",
                number, today, quote.interestPaid(), quote.penalRate(), term.getBookedRate(), quote.reversal());
        return accountService.getAccount(accountId);
    }

    private PreclosureQuote quoteFor(Account deposit, DepositAccountTerm term, LocalDate on) {
        BigDecimal reduction = deposit.getProduct().getPreClosureRateReduction();
        BigDecimal penalRate = term.getBookedRate().subtract(reduction == null ? BigDecimal.ZERO : reduction).max(BigDecimal.ZERO);
        // A recurring deposit earns on each payment from the day it arrived (PR 3e); a fixed one on its principal.
        List<TermDepositContribution> contributions = termDepositService.contributionsOf(term);
        BigDecimal atBooked = TermDepositService.interestFor(term, term.getBookedRate(), on, contributions);
        BigDecimal paid = TermDepositService.interestFor(term, penalRate, on, contributions);
        BigDecimal alreadyPaid = term.getInterestPaid();
        BigDecimal now = paid.subtract(alreadyPaid).max(BigDecimal.ZERO);
        BigDecimal recovered = alreadyPaid.subtract(paid).max(BigDecimal.ZERO);
        BigDecimal tax = payouts.withholdingTax(deposit, now);
        // The tax already taken, less the tax the penal interest bears in total; never more than was taken.
        BigDecimal refund = recovered.signum() > 0
                ? term.getInterestTaxWithheld().subtract(payouts.withholdingTax(deposit, paid)).max(BigDecimal.ZERO)
                : BigDecimal.ZERO;
        return new PreclosureQuote(on, ChronoUnit.DAYS.between(term.getStartDate(), on), term.getPrincipal(),
                term.getBookedRate(), penalRate, atBooked, paid, atBooked.subtract(paid), tax,
                deposit.getBalance().add(now).subtract(tax).subtract(recovered).add(refund),
                alreadyPaid, recovered, refund);
    }

    private DepositAccountTerm runningTerm(Account deposit) {
        if (!deposit.isTermDeposit()) {
            throw CbaException.badRequest("NOT_A_TERM_DEPOSIT", "Account " + deposit.getAccountNumber() + " is not a term deposit");
        }
        return termRepository.findFirstByAccountIdAndStatusIn(deposit.getId(), List.of(DepositAccountTerm.Status.ACTIVE))
                .orElseThrow(() -> CbaException.conflict("TERM_NOT_RUNNING",
                        "Account " + deposit.getAccountNumber() + " has no running term"));
    }
}
