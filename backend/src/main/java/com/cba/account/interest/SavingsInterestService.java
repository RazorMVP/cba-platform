package com.cba.account.interest;

import com.cba.account.Account;
import com.cba.account.AccountGlPosting;
import com.cba.account.AccountRepository;
import com.cba.account.Transaction;
import com.cba.account.TransactionRepository;
import com.cba.account.TransactionType;
import com.cba.product.DepositProduct;
import com.cba.product.InterestPostingPeriodType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.Month;
import java.time.temporal.TemporalAdjusters;

/**
 * Savings interest (plan {@code docs/plans/2026-12-21-deposit-open-items.md}, item 1). Interest accrues every night on
 * the closing balance and is owed — DR interest expense / CR Interest Payable (GL 2003) — then at the end of the
 * product's posting period it is credited to the balance gross (DR 2003 / CR the account) and withholding tax is taken
 * (DR the account / CR 2600). IFRS 9 §4.2.1 and Appendix A: the expense belongs to every day the money is held; the
 * credit is when the customer gets it, and when the tax is due (Deduction of Tax at Source (Withholding) Regulations
 * 2024). Until W the job credited each night's interest straight to the balance and took no tax.
 *
 * <p>Interest compounds when it is credited (W1a, as Fineract when compounding ≥ posting). Credits are in whole minor
 * units, rounded down; the part below a kobo stays accrued for the next period, so nothing is lost or invented.
 *
 * <p>Balances are changed directly, never through {@link Account#credit}: interest and its tax are the bank's entries,
 * not customer activity, and must not keep a dormant account awake (they never did — the old job set the balance too).
 * Callers hold the account (the nightly chunk, or a row lock).
 */
@Component
@RequiredArgsConstructor
public class SavingsInterestService {

    private static final String ACTOR = "system";

    private final AccountRepository accountRepository;
    private final TransactionRepository transactionRepository;
    private final AccountGlPosting accountGlPosting;
    private final WithholdingTax withholdingTax;

    /** What a credit put on the account. */
    public record Credited(BigDecimal interest, BigDecimal tax) {
        public static final Credited NONE = new Credited(BigDecimal.ZERO, BigDecimal.ZERO);

        public BigDecimal net() {
            return interest.subtract(tax);
        }
    }

    /** What would be credited now, and when the next credit is due. */
    public record Preview(BigDecimal accrued, LocalDate accruedThrough, BigDecimal creditable, BigDecimal withholdingTax,
                          BigDecimal net, InterestPostingPeriodType postingPeriod, LocalDate nextPostingDate) {}

    /** A savings-type account: not a term deposit, with a product. Term deposits earn at their booked rate (3a). */
    public static boolean earnsSavingsInterest(Account account) {
        return !account.isTermDeposit() && account.getProduct() != null;
    }

    /**
     * Accrues the nights after {@code interestAccruedThrough} through {@code date} on today's balance and posts them.
     * A null {@code interestAccruedThrough} (accounts from before V83, W4a) accrues one night. A rerun for the same
     * date posts nothing.
     *
     * @return the interest accrued now (4 dp; zero for no balance, no rate, or nothing due)
     */
    public BigDecimal accrueThrough(Account account, LocalDate date) {
        if (!earnsSavingsInterest(account)) return BigDecimal.ZERO;
        LocalDate from = account.getInterestAccruedThrough() == null
                ? date.minusDays(1) : account.getInterestAccruedThrough();
        if (!date.isAfter(from)) return BigDecimal.ZERO;

        DepositProduct product = account.getProduct();
        BigDecimal rate = product.getInterestRate();
        BigDecimal interest = BigDecimal.ZERO;
        if (rate != null && rate.signum() > 0 && account.getBalance().signum() > 0) {
            interest = DayCount.interest(account.getBalance(), rate, from, date, product.getDaysInYearType())
                    .setScale(4, RoundingMode.HALF_UP);
        }
        account.setInterestAccruedThrough(date);
        if (interest.signum() > 0) {
            account.setInterestAccrued(account.getInterestAccrued().add(interest));
            accountGlPosting.postTermInterestAccrual(account, interest, date,
                    "Savings interest accrual " + account.getAccountNumber(),
                    "SIA-" + account.getAccountNumber() + "-" + date);
        }
        accountRepository.save(account);
        return interest;
    }

    /**
     * Credits the interest accrued so far — in whole minor units — and takes withholding tax from it.
     *
     * @param tag makes the references unique per credit: the period end ({@code 2026-11-30}) or {@code M<date>}
     *            for a credit asked for by staff
     */
    public Credited credit(Account account, LocalDate date, String tag) {
        BigDecimal gross = creditable(account);
        if (gross.signum() <= 0) return Credited.NONE;
        String number = account.getAccountNumber();

        account.setInterestAccrued(account.getInterestAccrued().subtract(gross));
        BigDecimal before = account.getBalance();
        String reference = "INT-" + number + "-" + tag;
        change(account, gross, TransactionType.INTEREST_CREDIT, "Interest credited", reference);
        accountGlPosting.postTermInterestPayout(account, before, date,
                "Savings interest credited " + number, reference);

        BigDecimal tax = withholdingTax.on(account, gross);
        if (tax.signum() > 0) {
            before = account.getBalance();
            String taxReference = "WHT-" + number + "-" + tag;
            change(account, tax.negate(), TransactionType.WITHHOLDING_TAX, "Withholding tax on interest", taxReference);
            accountGlPosting.postWithholdingTax(account, before, date,
                    "Withholding tax on savings interest " + number, taxReference);
        }
        return new Credited(gross, tax);
    }

    /**
     * Writes off accrued interest below the currency's minor unit when the account closes (DR 2003 / CR interest
     * expense): it can never be credited, and the account won't accrue again.
     */
    public void releaseRemainder(Account account, LocalDate date) {
        BigDecimal remainder = account.getInterestAccrued();
        if (remainder.signum() == 0) return;
        account.setInterestAccrued(BigDecimal.ZERO);
        accountGlPosting.postTermInterestAccrual(account, remainder.negate(), date,
                "Savings interest below the minor unit released at closure " + account.getAccountNumber(),
                "SIR-" + account.getAccountNumber() + "-" + date);
        accountRepository.save(account);
    }

    /** The accrued interest that can be credited now: whole minor units, rounded down. */
    public static BigDecimal creditable(Account account) {
        return account.getInterestAccrued().setScale(WithholdingTax.minorDigits(account), RoundingMode.DOWN);
    }

    public Preview preview(Account account, LocalDate today) {
        BigDecimal gross = creditable(account);
        BigDecimal tax = withholdingTax.on(account, gross);
        InterestPostingPeriodType period = postingPeriod(account.getProduct());
        return new Preview(account.getInterestAccrued(), account.getInterestAccruedThrough(), gross, tax,
                gross.subtract(tax), period, nextPeriodEnd(period, today));
    }

    /** The product's posting period; MONTHLY when unset (the column's default). */
    public static InterestPostingPeriodType postingPeriod(DepositProduct product) {
        return product == null || product.getInterestPostingPeriodType() == null
                ? InterestPostingPeriodType.MONTHLY : product.getInterestPostingPeriodType();
    }

    /**
     * Whether {@code date} ends a posting period (W5a, calendar periods): the month's last day; the last day of March,
     * June, September or December; of June or December; of December.
     */
    public static boolean isPeriodEnd(InterestPostingPeriodType period, LocalDate date) {
        if (!date.equals(date.with(TemporalAdjusters.lastDayOfMonth()))) return false;
        Month month = date.getMonth();
        return switch (period) {
            case MONTHLY -> true;
            case QUARTERLY -> month.getValue() % 3 == 0;
            case BIANNUAL -> month == Month.JUNE || month == Month.DECEMBER;
            case ANNUAL -> month == Month.DECEMBER;
        };
    }

    /** The first period end on or after {@code date}. */
    public static LocalDate nextPeriodEnd(InterestPostingPeriodType period, LocalDate date) {
        LocalDate candidate = date.with(TemporalAdjusters.lastDayOfMonth());
        while (!isPeriodEnd(period, candidate)) {
            candidate = candidate.plusMonths(1).with(TemporalAdjusters.lastDayOfMonth());
        }
        return candidate;
    }

    private void change(Account account, BigDecimal signedAmount, TransactionType type, String description,
                        String reference) {
        account.setBalance(account.getBalance().add(signedAmount));
        accountRepository.save(account);
        transactionRepository.save(Transaction.of(account, type, signedAmount.abs(), account.getBalance(),
                description, reference, ACTOR));
    }
}
