package com.cba.account.term;

import com.cba.account.Account;
import com.cba.account.AccountGlPosting;
import com.cba.account.AccountRepository;
import com.cba.account.AccountService;
import com.cba.account.AccountStatus;
import com.cba.account.Transaction;
import com.cba.account.TransactionRepository;
import com.cba.account.TransactionType;
import com.cba.common.reference.ReferenceKind;
import com.cba.common.reference.ReferenceNumbers;
import com.cba.system.GlobalConfiguration;
import com.cba.system.GlobalConfigurationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Currency;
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

    static final String WITHHOLDING_TAX_CONFIG = "withholding-tax-on-deposit-interest";
    private static final String ACTOR = "system";

    private final AccountRepository accountRepository;
    private final AccountService accountService;
    private final AccountGlPosting accountGlPosting;
    private final TransactionRepository transactionRepository;
    private final ReferenceNumbers referenceNumbers;
    private final GlobalConfigurationRepository globalConfigRepository;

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

    /** Withholding tax on {@code interest}, in the currency's minor units; zero when exempt or switched off. */
    public BigDecimal withholdingTax(Account deposit, BigDecimal interest) {
        if (interest.signum() <= 0 || deposit.getCustomer().isWithholdingTaxExempt()) return BigDecimal.ZERO;
        long percent = globalConfigRepository.findByName(WITHHOLDING_TAX_CONFIG)
                .filter(c -> c.isEnabled() && c.getNumericValue() != null)
                .map(GlobalConfiguration::getNumericValue)
                .orElse(0L);
        if (percent <= 0) return BigDecimal.ZERO;
        int digits = Math.max(0, Currency.getInstance(deposit.getCurrencyCode()).getDefaultFractionDigits());
        return interest.multiply(BigDecimal.valueOf(percent))
                .divide(BigDecimal.valueOf(100), digits, RoundingMode.HALF_UP);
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
