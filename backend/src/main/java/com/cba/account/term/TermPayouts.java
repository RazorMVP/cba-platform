package com.cba.account.term;

import com.cba.account.Account;
import com.cba.account.AccountGlPosting;
import com.cba.account.AccountRepository;
import com.cba.account.AccountService;
import com.cba.account.AccountStatus;
import com.cba.account.Transaction;
import com.cba.account.TransactionRepository;
import com.cba.account.TransactionType;
import com.cba.account.interest.WithholdingTax;
import com.cba.common.reference.ReferenceKind;
import com.cba.common.reference.ReferenceNumbers;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * The money steps a term deposit takes when its term ends — at maturity (3b) or by pre-closure (3c): interest paid
 * from Interest Payable (DR 2003 / CR the deposit), withholding tax taken (DR the deposit / CR 2600, D4a), and money
 * paid out to another account of the customer. Always called inside the caller's transaction, with the deposit
 * locked and its term already closed (so the term-deposit lock no longer applies).
 */
@Component
@RequiredArgsConstructor
public class TermPayouts {

    private static final String ACTOR = "system";

    private final AccountRepository accountRepository;
    private final AccountService accountService;
    private final AccountGlPosting accountGlPosting;
    private final TransactionRepository transactionRepository;
    private final ReferenceNumbers referenceNumbers;
    private final WithholdingTax withholdingTax;

    /**
     * Credits {@code interest} to the deposit and takes withholding tax from it.
     *
     * @param tag  makes the references unique per term end (the maturity date, or {@code PC<date>} for pre-closure)
     * @param when how the description reads, e.g. "at maturity"
     * @return the withholding tax taken
     */
    public BigDecimal payInterest(Account deposit, BigDecimal interest, LocalDate date, String tag, String when) {
        String number = deposit.getAccountNumber();
        if (interest.signum() > 0) {
            BigDecimal before = deposit.getBalance();
            String reference = "TDP-" + number + "-" + tag;
            change(deposit, interest, TransactionType.TERM_INTEREST_CREDIT, "Term deposit interest", reference);
            accountGlPosting.postTermInterestPayout(deposit, before, date,
                    "Term deposit " + number + " interest paid " + when, reference);
        }
        BigDecimal tax = withholdingTax(deposit, interest);
        if (tax.signum() > 0) {
            BigDecimal before = deposit.getBalance();
            String reference = "WHT-" + number + "-" + tag;
            change(deposit, tax.negate(), TransactionType.WITHHOLDING_TAX, "Withholding tax on interest", reference);
            accountGlPosting.postWithholdingTax(deposit, before, date,
                    "Withholding tax on term deposit " + number + " interest", reference);
        }
        return tax;
    }

    /**
     * A periodic payout (deposit open items P2a): {@code interest} paid from Interest Payable to the deposit's payout
     * account (DR 2003 / CR it), then withholding tax taken there (DR it / CR 2600). Both journals are recorded against
     * the deposit, whose 2003 they settle. The payout account's balance is set directly, as savings interest is (W):
     * interest is the bank's entry and doesn't keep a dormant account awake. The caller has locked both accounts and
     * checked the payout account can take money ({@link #targetRefusal}).
     *
     * @param tag makes the references unique per payout (the payout date)
     * @return the withholding tax taken
     */
    public BigDecimal payInterestTo(Account deposit, Account payoutAccount, BigDecimal interest, LocalDate date, String tag) {
        String number = deposit.getAccountNumber();
        BigDecimal before = payoutAccount.getBalance();
        String reference = "TDP-" + number + "-" + tag;
        set(payoutAccount, interest, TransactionType.TERM_INTEREST_CREDIT, "Interest from term deposit " + number, reference);
        accountGlPosting.postTermInterestPayout(payoutAccount, before, deposit.getId(), date,
                "Term deposit " + number + " interest paid out " + tag, reference);
        BigDecimal tax = withholdingTax(deposit, interest);
        if (tax.signum() > 0) {
            BigDecimal taxBefore = payoutAccount.getBalance();
            String taxReference = "WHT-" + number + "-" + tag;
            set(payoutAccount, tax.negate(), TransactionType.WITHHOLDING_TAX,
                    "Withholding tax on interest from term deposit " + number, taxReference);
            accountGlPosting.postWithholdingTax(payoutAccount, taxBefore, deposit.getId(), date,
                    "Withholding tax on term deposit " + number + " interest", taxReference);
        }
        return tax;
    }

    /**
     * Pre-closure of a deposit that paid interest out above the early-closure rate (P3a): the excess comes back from
     * the deposit (DR it / CR 2003 — Interest Payable then owes nothing), and the withholding tax taken on it is given
     * back (DR 2600 / CR it). The customer loses exactly the net interest they received above the penal amount.
     */
    public void recoverInterest(Account deposit, BigDecimal excess, BigDecimal taxRefund, LocalDate date, String tag) {
        String number = deposit.getAccountNumber();
        if (excess.signum() > 0) {
            BigDecimal before = deposit.getBalance();
            String reference = "TDX-" + number + "-" + tag;
            set(deposit, excess.negate(), TransactionType.TERM_INTEREST_RECOVERY,
                    "Interest paid above the early-closure rate taken back", reference);
            accountGlPosting.postTermInterestPayout(deposit, before, date,
                    "Term deposit " + number + " pre-closure: interest paid above the penal rate recovered", reference);
        }
        if (taxRefund.signum() > 0) {
            BigDecimal before = deposit.getBalance();
            String reference = "WHR-" + number + "-" + tag;
            set(deposit, taxRefund, TransactionType.WITHHOLDING_TAX_REFUND,
                    "Withholding tax on recovered interest given back", reference);
            accountGlPosting.postWithholdingTax(deposit, before, date,
                    "Term deposit " + number + " pre-closure: withholding tax on recovered interest given back", reference);
        }
    }

    /** Withholding tax on {@code interest}, in the currency's minor units; zero when exempt or switched off. */
    public BigDecimal withholdingTax(Account deposit, BigDecimal interest) {
        return withholdingTax.on(deposit, interest);
    }

    /** Why money can't go from {@code deposit} to {@code targetId}, or null when it can. */
    public String targetRefusal(Account deposit, UUID targetId) {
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

    /** Moves {@code amount} from the deposit to {@code targetId}; one transfer journal, tagged with the deposit. */
    public void payOut(Account deposit, UUID targetId, BigDecimal amount, LocalDate date, String when) {
        String reference = referenceNumbers.next(ReferenceKind.TRANSACTION);
        BigDecimal depositBefore = deposit.getBalance();
        change(deposit, amount.negate(), TransactionType.MATURITY_TRANSFER, "Term deposit paid out " + when, reference);
        AccountService.BalanceChange credit = accountService.creditForSubledger(targetId, amount,
                TransactionType.MATURITY_TRANSFER, "Term deposit " + deposit.getAccountNumber() + " paid out " + when,
                reference, ACTOR);
        accountGlPosting.postMaturityTransfer(deposit, depositBefore, credit.account(), credit.before(), date,
                "Term deposit " + deposit.getAccountNumber() + " paid out " + when, reference);
    }

    /** A bank entry on {@code account} (interest, its tax): the balance set directly, no dormancy reset (W). */
    private void set(Account account, BigDecimal signedAmount, TransactionType type, String description, String reference) {
        account.setBalance(account.getBalance().add(signedAmount));
        accountRepository.save(account);
        transactionRepository.save(Transaction.of(account, type, signedAmount.abs(), account.getBalance(),
                description, reference, ACTOR));
    }

    /** A change to the deposit's own balance (positive = credit), with its customer transaction. */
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
