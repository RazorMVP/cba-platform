package com.cba.account;

import com.cba.accounting.FinancialActivityAccount.FinancialActivity;
import com.cba.accounting.FunctionalCurrency;
import com.cba.accounting.GlAccount;
import com.cba.accounting.GlAccountingService;
import com.cba.accounting.GlAccountingService.JournalLine;
import com.cba.accounting.JournalEntry;
import com.cba.currency.ExchangeRateService;
import com.cba.product.DepositProduct;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Posts deposit-account balance changes to the general ledger, in the same transaction
 * as the balance change. Every caller passes the balance <em>before</em> the change; the
 * account already holds the balance after it.
 *
 * <p>GL accounts are resolved from the deposit product's own GL links first, then from
 * the financial-activity mapping. When neither exists the transaction is rejected
 * ({@code ACTIVITY_NOT_MAPPED}), so no balance ever moves without a journal.
 *
 * <p>A credit balance is a deposit (liability, savings control). A debit balance is an
 * overdraft, which is a loan to the customer (asset, overdraft portfolio), not a negative
 * deposit (FFIEC Call Report RC-E; IAS 32 §42). A change that crosses zero posts to both.
 */
@Component
@RequiredArgsConstructor
public class AccountGlPosting {

    private final GlAccountingService gl;
    private final FunctionalCurrency functionalCurrency;
    private final ExchangeRateService exchangeRateService;

    /** Teller cash in or out: the counter-entry is Cash at Teller. */
    public String postCashMovement(Account account, BigDecimal balanceBefore, LocalDate date,
                                   String description, String reference) {
        List<JournalLine> lines = new ArrayList<>(balanceChangeLines(account, balanceBefore));
        lines.add(counterLine(gl.activityAccount(FinancialActivity.ASSET_CASH_AT_TELLER),
                account.getBalance().subtract(balanceBefore), account.getCurrencyCode()));
        return gl.postJournal(lines, date, description, JournalEntry.EntityType.ACCOUNT, account.getId(), reference);
    }

    /**
     * Card clearing: the counter-entry is the card scheme settlement payable (GL 2300). A debit
     * (purchase cleared, ATM cash) moves part of the deposit to what the bank owes the scheme
     * (IFRS 9 §3.3.1; IAS 32 §11); a refund moves it back. The authorization hold before it
     * posted nothing.
     */
    public String postCardSettlement(Account account, BigDecimal balanceBefore, LocalDate date,
                                     String description, String reference) {
        return postCardSettlement(account, balanceBefore, CardCharges.NONE, false, date, description, reference);
    }

    /**
     * Card clearing with its interchange and scheme fees, in one journal (backlog 15b). 2300 is one
     * net payable per scheme (IAS 32 §42), so interchange earned lowers it and interchange paid and
     * scheme fees raise it; income and expense are shown gross (IFRS 15 B35, B37; IAS 1 §32):
     * <pre>
     *   interchange EARNED:  DR 2300 / CR 4005 Card Interchange Income
     *   interchange PAID:    DR 5007 Card Interchange Expense / CR 2300
     *   scheme fees:         DR 5006 Card Scheme Fees / CR 2300
     * </pre>
     * A refund ({@code reversal}) posts the opposite for the figures it reverses. Income and expense
     * are recorded in the functional currency through the FX position (IAS 21 §21). A fee account is
     * resolved only when its amount is above zero, so a debit without fees needs no new mapping.
     */
    public String postCardSettlement(Account account, BigDecimal balanceBefore, CardCharges charges, boolean reversal,
                                     LocalDate date, String description, String reference) {
        String ccy = account.getCurrencyCode();
        GlAccount payable = gl.activityAccount(FinancialActivity.LIABILITY_CARD_SETTLEMENT);
        List<JournalLine> lines = new ArrayList<>(balanceChangeLines(account, balanceBefore));
        lines.add(counterLine(payable, account.getBalance().subtract(balanceBefore), ccy));
        addCardChargeLines(lines, payable, charges, reversal, ccy);
        return gl.postJournal(lines, date, description, JournalEntry.EntityType.CARD, account.getId(), reference);
    }

    /**
     * A prepaid wallet load or unload (backlog 15c): the counter-entry is 2500 Prepaid Card Liabilities.
     * A load moves part of the deposit to the wallet (DR deposit / CR 2500); an unload redeems it (DR 2500 /
     * CR deposit). The wallet is money on deposit not linked to a current or savings account (CBN
     * stored-value guidelines), a separate financial liability (IAS 32 §11; IFRS 9 §4.2.1).
     */
    public String postPrepaidCardMovement(Account account, BigDecimal balanceBefore, LocalDate date,
                                          String description, String reference, UUID cardId) {
        List<JournalLine> lines = new ArrayList<>(balanceChangeLines(account, balanceBefore));
        lines.add(counterLine(gl.activityAccount(FinancialActivity.LIABILITY_PREPAID_CARD),
                account.getBalance().subtract(balanceBefore), account.getCurrencyCode()));
        return gl.postJournal(lines, date, description, JournalEntry.EntityType.CARD, cardId, reference);
    }

    /**
     * Prepaid spend cleared (backlog 15c, D5a): the bank's obligation to the cardholder moves to the scheme
     * (IFRS 9 §3.3.1) — DR 2500 / CR 2300 — with interchange and scheme fees exactly as a debit card's
     * clearing (backlog 15b). A refund ({@code reversal}) posts the opposite for the figures it reverses.
     */
    public String postPrepaidCardClearing(BigDecimal amount, String currency, CardCharges charges, boolean reversal,
                                          LocalDate date, String description, String reference, UUID cardId) {
        GlAccount wallet = gl.activityAccount(FinancialActivity.LIABILITY_PREPAID_CARD);
        GlAccount payable = gl.activityAccount(FinancialActivity.LIABILITY_CARD_SETTLEMENT);
        List<JournalLine> lines = new ArrayList<>();
        lines.add(reversal ? JournalLine.credit(wallet, amount, currency) : JournalLine.debit(wallet, amount, currency));
        lines.add(reversal ? JournalLine.debit(payable, amount, currency) : JournalLine.credit(payable, amount, currency));
        addCardChargeLines(lines, payable, charges, reversal, currency);
        return gl.postJournal(lines, date, description, JournalEntry.EntityType.CARD, cardId, reference);
    }

    /**
     * Interchange and scheme-fee lines on 2300 and the P&amp;L (backlog 15b), after the journal's other
     * balance-sheet lines (addProfitOrLoss needs them in first).
     */
    private void addCardChargeLines(List<JournalLine> lines, GlAccount payable, CardCharges charges, boolean reversal,
                                    String ccy) {
        BigDecimal interchange = charges.interchange();
        boolean earned = charges.direction() == CardInterchangeDirection.EARNED;
        BigDecimal fee = charges.schemeFee();
        // Balance-sheet lines first: addProfitOrLoss needs them all in before it balances the P&L.
        // Lowering 2300 is a debit; raising it is a credit. A reversal flips each line.
        if (interchange.signum() > 0) {
            lines.add(earned != reversal ? JournalLine.debit(payable, interchange, ccy)
                                         : JournalLine.credit(payable, interchange, ccy));
        }
        if (fee.signum() > 0) {
            lines.add(reversal ? JournalLine.debit(payable, fee, ccy) : JournalLine.credit(payable, fee, ccy));
        }
        if (interchange.signum() > 0) {
            if (earned) {
                addProfitOrLoss(lines, gl.activityAccount(FinancialActivity.INCOME_CARD_INTERCHANGE), interchange,
                        reversal ? JournalEntry.EntryType.DEBIT : JournalEntry.EntryType.CREDIT, ccy);
            } else {
                addProfitOrLoss(lines, gl.activityAccount(FinancialActivity.EXPENSE_CARD_INTERCHANGE), interchange,
                        reversal ? JournalEntry.EntryType.CREDIT : JournalEntry.EntryType.DEBIT, ccy);
            }
        }
        if (fee.signum() > 0) {
            addProfitOrLoss(lines, gl.activityAccount(FinancialActivity.EXPENSE_CARD_SCHEME_FEES), fee,
                    reversal ? JournalEntry.EntryType.CREDIT : JournalEntry.EntryType.DEBIT, ccy);
        }
    }

    /**
     * A card scheme's net settlement (the cash leg, backlog 15b): the bank pays the scheme what 2300
     * holds for it from its settlement-bank account (positive {@code amount}: DR 2300 / CR 1003), or
     * receives it when the scheme owes the bank (negative: DR 1003 / CR 2300). One currency, no FX.
     */
    public String postCardSchemeSettlement(BigDecimal amount, String currency, LocalDate date, String description,
                                           UUID settlementId, String reference) {
        return postCardSchemeSettlement(amount, amount, currency, date, description, settlementId, reference);
    }

    /**
     * A card scheme's net settlement when the scheme's figure differs from the expected net within
     * tolerance (backlog 15d, decision D7a). 2300 is cleared at what the bank owed ({@code expected}),
     * 1003 moves by what was actually paid or received ({@code amount}), and the difference goes to
     * 1004 Card Settlement Differences on whichever side balances — never netted into 2300 (IAS 1 §32).
     * A debit on 1004 is a claim on the scheme, a credit an obligation to it, pending investigation
     * (IFRS 9 §3.1.1). Signs: positive = the bank pays the scheme.
     * <pre>
     *   expected  &gt; 0: DR 2300 |expected|      expected &lt; 0: CR 2300 |expected|
     *   amount    &gt; 0: CR 1003 |amount|        amount   &lt; 0: DR 1003 |amount|
     *   rest:     DR or CR 1004
     * </pre>
     * Zero lines are left out, so equal figures give the two-line journal of {@link
     * #postCardSchemeSettlement(BigDecimal, String, LocalDate, String, UUID, String)} and 1004 needn't be mapped.
     */
    public String postCardSchemeSettlement(BigDecimal amount, BigDecimal expected, String currency, LocalDate date,
                                           String description, UUID settlementId, String reference) {
        GlAccount payable = gl.activityAccount(FinancialActivity.LIABILITY_CARD_SETTLEMENT);
        GlAccount bank = gl.activityAccount(FinancialActivity.ASSET_CARD_SCHEME_SETTLEMENT);
        List<JournalLine> lines = new ArrayList<>(3);
        if (expected.signum() != 0) {
            lines.add(expected.signum() > 0 ? JournalLine.debit(payable, expected.abs(), currency)
                                            : JournalLine.credit(payable, expected.abs(), currency));
        }
        if (amount.signum() != 0) {
            lines.add(amount.signum() > 0 ? JournalLine.credit(bank, amount.abs(), currency)
                                          : JournalLine.debit(bank, amount.abs(), currency));
        }
        // Debits − credits so far: expected − amount. What's left balances on 1004.
        BigDecimal rest = expected.subtract(amount);
        if (rest.signum() != 0) {
            GlAccount differences = gl.activityAccount(FinancialActivity.ASSET_CARD_SETTLEMENT_DIFFERENCES);
            lines.add(rest.signum() > 0 ? JournalLine.credit(differences, rest, currency)
                                        : JournalLine.debit(differences, rest.negate(), currency));
        }
        return gl.postJournal(lines, date, description, JournalEntry.EntityType.CARD, settlementId, reference);
    }

    /**
     * An external payment's customer leg (backlog 1): the counter-entry is 2400 Outgoing Payments in
     * Transit. The submit debit moves part of the deposit to an obligation to remit (DR deposit /
     * CR 2400); a return credits it back (DR 2400 / CR deposit). The obligation ends only when the
     * bank pays out ({@link #postExternalPaymentSettlement}; IFRS 9 §3.3.1, B3.3.1(a); IAS 32 §11).
     */
    public String postExternalPaymentMovement(Account account, BigDecimal balanceBefore, LocalDate date,
                                              String description, String reference, UUID paymentId) {
        List<JournalLine> lines = new ArrayList<>(balanceChangeLines(account, balanceBefore));
        lines.add(counterLine(gl.activityAccount(FinancialActivity.LIABILITY_EXTERNAL_PAYMENT_IN_TRANSIT),
                account.getBalance().subtract(balanceBefore), account.getCurrencyCode()));
        return gl.postJournal(lines, date, description, JournalEntry.EntityType.PAYMENT, paymentId, reference);
    }

    /**
     * An external payment settled: the bank paid it out of its nostro, so the obligation to remit
     * is discharged (DR 2400 / CR nostro). One currency, no FX.
     */
    public String postExternalPaymentSettlement(BigDecimal amount, String currency, LocalDate date,
                                                String description, String reference, UUID paymentId) {
        GlAccount inTransit = gl.activityAccount(FinancialActivity.LIABILITY_EXTERNAL_PAYMENT_IN_TRANSIT);
        GlAccount nostro = gl.activityAccount(FinancialActivity.ASSET_EXTERNAL_PAYMENT_NOSTRO);
        return gl.postJournal(List.of(JournalLine.debit(inTransit, amount, currency),
                        JournalLine.credit(nostro, amount, currency)),
                date, description, JournalEntry.EntityType.PAYMENT, paymentId, reference);
    }

    /**
     * Account-to-account movement (transfer, standing order, reversal). Same currency: the
     * two balance changes offset each other. Cross-currency: each foreign leg is balanced
     * through the FX position account in its own currency, with the functional-currency
     * equivalent at the spot rate (IAS 21 §21); any functional-currency residual is a
     * realised exchange difference and goes to profit or loss (IAS 21 §28).
     */
    public String postTransfer(Account source, BigDecimal sourceBefore,
                               Account destination, BigDecimal destinationBefore,
                               LocalDate date, String description, String reference, UUID paymentId) {
        return postAccountToAccount(source, sourceBefore, destination, destinationBefore, date, description,
                reference, JournalEntry.EntityType.PAYMENT, paymentId);
    }

    /**
     * A term deposit funded from the customer's own account at activation (PR 3a, D5a): the same lines as a
     * transfer, recorded against the deposit account. Same currency only (the caller checks it).
     */
    public String postTermDepositFunding(Account source, BigDecimal sourceBefore, Account deposit, BigDecimal depositBefore,
                                         LocalDate date, String description, String reference) {
        return postAccountToAccount(source, sourceBefore, deposit, depositBefore, date, description,
                reference, JournalEntry.EntityType.ACCOUNT, deposit.getId());
    }

    /**
     * Interest accrued on a term deposit (PR 3a) or a savings account (deposit open items W1a): owed to the customer,
     * not yet paid or credited, so it goes to Interest Payable (GL 2003) in the account's currency, and the expense is
     * recorded in the functional currency (IAS 21 §21, see {@link #balanceWith}). IFRS 9 §4.2.1 and Appendix A
     * (amortised cost): interest is an expense of every day the deposit is held, whenever it is paid. A negative
     * amount reverses accrued interest (term pre-closure, 3c, IFRS 9 B5.4.6; a savings remainder below the minor unit
     * released at closure).
     */
    public String postTermInterestAccrual(Account account, BigDecimal amount, LocalDate date,
                                          String description, String reference) {
        String ccy = account.getCurrencyCode();
        GlAccount payable = gl.activityAccount(FinancialActivity.LIABILITY_INTEREST_PAYABLE);
        List<JournalLine> lines = new ArrayList<>(4);
        lines.add(amount.signum() >= 0
                ? JournalLine.credit(payable, amount, ccy)
                : JournalLine.debit(payable, amount.negate(), ccy));
        balanceWith(lines, interestOnSavings(account.getProduct()), ccy);
        return gl.postJournal(lines, date, description, JournalEntry.EntityType.ACCOUNT, account.getId(), reference);
    }

    /**
     * Accrued interest credited to the customer — a term deposit's at maturity or pre-closure (PR 3b, 3c), a savings
     * account's at period end (deposit open items W1a): what was accrued to Interest Payable (2003) becomes the
     * customer's balance — DR 2003 / CR the account. No profit or loss: the expense was recorded day by day.
     */
    public String postTermInterestPayout(Account deposit, BigDecimal balanceBefore, LocalDate date,
                                         String description, String reference) {
        return postTermInterestPayout(deposit, balanceBefore, deposit.getId(), date, description, reference);
    }

    /**
     * As above, on {@code credited} but recorded against {@code entityId}: a term deposit's periodic payout (deposit
     * open items P2a) lands in another account of the customer, and is recorded against the deposit whose 2003 it
     * settles. A balance that went down is a recovery (P3a): DR the account / CR 2003.
     */
    public String postTermInterestPayout(Account credited, BigDecimal balanceBefore, UUID entityId, LocalDate date,
                                         String description, String reference) {
        List<JournalLine> lines = new ArrayList<>(balanceChangeLines(credited, balanceBefore));
        balanceInCurrency(lines, gl.activityAccount(FinancialActivity.LIABILITY_INTEREST_PAYABLE), credited.getCurrencyCode());
        return gl.postJournal(lines, date, description, JournalEntry.EntityType.ACCOUNT, entityId, reference);
    }

    /**
     * Withholding tax taken from interest when it is credited — term deposits (PR 3b, D4a) and savings (W2a): DR the
     * account / CR Withholding Tax Payable (2600), in the account's currency, owed to the tax authority until remitted.
     */
    public String postWithholdingTax(Account deposit, BigDecimal balanceBefore, LocalDate date,
                                     String description, String reference) {
        return postWithholdingTax(deposit, balanceBefore, deposit.getId(), date, description, reference);
    }

    /**
     * As above, on {@code taxed} but recorded against {@code entityId} (a periodic payout's account, P2a). A balance
     * that went up is a refund of tax taken (P3a): DR 2600 / CR the account.
     */
    public String postWithholdingTax(Account taxed, BigDecimal balanceBefore, UUID entityId, LocalDate date,
                                     String description, String reference) {
        List<JournalLine> lines = new ArrayList<>(balanceChangeLines(taxed, balanceBefore));
        balanceInCurrency(lines, gl.activityAccount(FinancialActivity.LIABILITY_WITHHOLDING_TAX), taxed.getCurrencyCode());
        return gl.postJournal(lines, date, description, JournalEntry.EntityType.ACCOUNT, entityId, reference);
    }

    /** A matured deposit's money moved to its maturity target (PR 3b): transfer lines, recorded against the deposit. */
    public String postMaturityTransfer(Account deposit, BigDecimal depositBefore, Account target, BigDecimal targetBefore,
                                       LocalDate date, String description, String reference) {
        return postAccountToAccount(deposit, depositBefore, target, targetBefore, date, description,
                reference, JournalEntry.EntityType.ACCOUNT, deposit.getId());
    }

    private String postAccountToAccount(Account source, BigDecimal sourceBefore,
                                        Account destination, BigDecimal destinationBefore,
                                        LocalDate date, String description, String reference,
                                        JournalEntry.EntityType entityType, UUID entityId) {
        List<JournalLine> lines = new ArrayList<>();
        lines.addAll(balanceChangeLines(source, sourceBefore));
        lines.addAll(balanceChangeLines(destination, destinationBefore));

        String srcCcy = source.getCurrencyCode();
        String dstCcy = destination.getCurrencyCode();
        if (!srcCcy.equalsIgnoreCase(dstCcy)) {
            String functional = functionalCurrency.get();
            // Signed movement of each customer balance: positive = the bank owes more.
            addFxLeg(lines, srcCcy, source.getBalance().subtract(sourceBefore), functional);
            addFxLeg(lines, dstCcy, destination.getBalance().subtract(destinationBefore), functional);
            balanceResidual(lines, functional, gl.activityAccount(FinancialActivity.INCOME_FX_GAIN_LOSS));
        }
        return gl.postJournal(lines, date, description, entityType, entityId, reference);
    }

    /**
     * Teller count difference at session close: over is a gain, short a loss, recorded in
     * the functional currency (see {@link #balanceWith}).
     */
    public String postCashCountDifference(BigDecimal difference, String currency, LocalDate date,
                                          String description, UUID sessionId) {
        List<JournalLine> lines = new ArrayList<>(4);
        lines.add(counterLine(gl.activityAccount(FinancialActivity.ASSET_CASH_AT_TELLER), difference, currency));
        balanceWith(lines, gl.activityAccount(FinancialActivity.EXPENSE_CASH_OVER_SHORT), currency);
        return gl.postJournal(lines, date, description, JournalEntry.EntityType.TELLER_CASH, sessionId, null);
    }

    // ── Lines ────────────────────────────────────────────────────────────────

    /**
     * Adds an income or expense line of {@code amount} in {@code currency}, recorded in the
     * functional currency (IAS 21 §21). In a foreign currency the amount first goes through
     * the FX position, exactly as {@link #balanceWith} does. Call it after every
     * balance-sheet line of the journal is in: the functional-currency lines must balance
     * before each call, so the residual it books is this amount's equivalent alone.
     */
    public void addProfitOrLoss(List<JournalLine> lines, GlAccount account, BigDecimal amount,
                                JournalEntry.EntryType side, String currency) {
        if (amount.signum() == 0) return;
        String functional = functionalCurrency.get();
        if (currency.equalsIgnoreCase(functional)) {
            lines.add(new JournalLine(account, side, amount, currency));
            return;
        }
        // An income credit leaves the foreign currency short of credits: the position
        // takes the credit, and its equivalent becomes the functional-currency income.
        BigDecimal increase = side == JournalEntry.EntryType.CREDIT ? amount.negate() : amount;
        addFxLeg(lines, currency, increase, functional);
        balanceResidual(lines, functional, account);
    }

    /** Lines that move the account's GL balance from {@code before} to its current balance. */
    public List<JournalLine> balanceChangeLines(Account account, BigDecimal before) {
        BigDecimal after = account.getBalance();
        String ccy = account.getCurrencyCode();
        List<JournalLine> lines = new ArrayList<>(2);

        BigDecimal depositDelta = positivePart(after).subtract(positivePart(before));
        if (depositDelta.signum() > 0) {
            lines.add(JournalLine.credit(savingsControl(account), depositDelta, ccy));
        } else if (depositDelta.signum() < 0) {
            lines.add(JournalLine.debit(savingsControl(account), depositDelta.negate(), ccy));
        }

        BigDecimal overdraftDelta = positivePart(after.negate()).subtract(positivePart(before.negate()));
        if (overdraftDelta.signum() > 0) {
            lines.add(JournalLine.debit(overdraftPortfolio(account.getProduct()), overdraftDelta, ccy));
        } else if (overdraftDelta.signum() < 0) {
            lines.add(JournalLine.credit(overdraftPortfolio(account.getProduct()), overdraftDelta.negate(), ccy));
        }
        return lines;
    }

    /** The line that balances a customer balance change of {@code increase}. */
    private static JournalLine counterLine(GlAccount account, BigDecimal increase, String currency) {
        return increase.signum() >= 0
                ? JournalLine.debit(account, increase, currency)
                : JournalLine.credit(account, increase.negate(), currency);
    }

    /**
     * Balances one foreign-currency leg. A customer balance that rose (the bank owes more
     * in that currency) is balanced by a debit to the position; its functional-currency
     * equivalent goes the other way. Functional-currency legs need no position line.
     */
    private void addFxLeg(List<JournalLine> lines, String currency, BigDecimal increase, String functional) {
        if (currency.equalsIgnoreCase(functional) || increase.signum() == 0) return;
        BigDecimal rate = exchangeRateService.getRate(currency, functional).getRate();
        BigDecimal equivalent = increase.abs().multiply(rate).setScale(4, RoundingMode.HALF_UP);
        GlAccount position = gl.activityAccount(FinancialActivity.ASSET_FX_POSITION);
        GlAccount positionEquivalent = gl.activityAccount(FinancialActivity.ASSET_FX_POSITION_EQUIVALENT);
        // The equivalent line is tagged with the currency it values, so the revaluation
        // job can carry each currency's position at its own closing rate (IAS 21 §23).
        if (increase.signum() > 0) {
            lines.add(JournalLine.debit(position, increase, currency));
            lines.add(JournalLine.credit(positionEquivalent, equivalent, functional).withPosition(currency));
        } else {
            lines.add(JournalLine.credit(position, increase.negate(), currency));
            lines.add(JournalLine.debit(positionEquivalent, equivalent, functional).withPosition(currency));
        }
    }

    /**
     * Balances the lines with an income or expense account. Income and expenses are
     * recorded in the functional currency at the spot rate (IAS 21 §21): in a foreign
     * currency the imbalance first goes through the FX position, so the bank's exposure
     * from it is revalued with the rest of the position, and the P&amp;L line is the
     * functional-currency equivalent.
     */
    /**
     * Balances the lines in their own currency on a balance-sheet account (2003, 2600): unlike {@link #balanceWith},
     * nothing goes through the FX position — the liability is owed in that currency.
     */
    private static void balanceInCurrency(List<JournalLine> lines, GlAccount account, String currency) {
        BigDecimal net = net(lines, currency);
        if (net.signum() == 0) return;
        lines.add(net.signum() > 0
                ? JournalLine.credit(account, net, currency)
                : JournalLine.debit(account, net.negate(), currency));
    }

    private void balanceWith(List<JournalLine> lines, GlAccount incomeOrExpense, String currency) {
        String functional = functionalCurrency.get();
        if (!currency.equalsIgnoreCase(functional)) {
            addFxLeg(lines, currency, net(lines, currency).negate(), functional);
        }
        balanceResidual(lines, functional, incomeOrExpense);
    }

    /** Puts the functional-currency imbalance (rate and rounding differences) on {@code account}. */
    private static void balanceResidual(List<JournalLine> lines, String functional, GlAccount account) {
        BigDecimal net = net(lines, functional);
        if (net.signum() == 0) return;
        lines.add(net.signum() > 0
                ? JournalLine.credit(account, net, functional)
                : JournalLine.debit(account, net.negate(), functional));
    }

    /** Debits minus credits of the lines in {@code currency}. */
    private static BigDecimal net(List<JournalLine> lines, String currency) {
        return lines.stream()
                .filter(l -> l.currencyCode().equalsIgnoreCase(currency))
                .map(l -> l.side() == JournalEntry.EntryType.DEBIT ? l.amount() : l.amount().negate())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    // ── Account resolution: product link first, then activity mapping ────────

    /**
     * The liability a credit balance sits in: the product's own link, else Time Deposits (2002) for an account opened
     * with a term — reported apart from savings in CBN returns — else Savings Control (2001). FIXED_DEPOSIT accounts
     * opened before PR 3a have no term and stay on 2001, where their earlier postings are.
     */
    private GlAccount savingsControl(Account account) {
        DepositProduct p = account.getProduct();
        if (p != null && p.getSavingsControlAccount() != null) return p.getSavingsControlAccount();
        return gl.activityAccount(account.isTermDeposit()
                ? FinancialActivity.LIABILITY_TIME_DEPOSITS : FinancialActivity.LIABILITY_SAVINGS_CONTROL);
    }

    private GlAccount overdraftPortfolio(DepositProduct p) {
        return p != null && p.getOverdraftPortfolioControlAccount() != null
                ? p.getOverdraftPortfolioControlAccount() : gl.activityAccount(FinancialActivity.ASSET_OVERDRAFT_PORTFOLIO);
    }

    private GlAccount interestOnSavings(DepositProduct p) {
        return p != null && p.getInterestOnSavingsAccount() != null
                ? p.getInterestOnSavingsAccount() : gl.activityAccount(FinancialActivity.EXPENSE_INTEREST_ON_SAVINGS);
    }

    private static BigDecimal positivePart(BigDecimal v) {
        return v.signum() > 0 ? v : BigDecimal.ZERO;
    }
}
