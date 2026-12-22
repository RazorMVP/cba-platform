package com.cba.account.term;

import com.cba.account.Account;
import com.cba.common.exception.CbaException;
import com.cba.notification.NotificationDispatchService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Reminds a recurring deposit's customer of an instalment (deposit open items N1a; plan
 * docs/plans/2026-12-21-deposit-open-items.md).
 *
 * <p><b>Due:</b> an instalment not yet fully paid whose due date is today or within the product's
 * {@code instalmentReminderDays} — so a run that was missed (server down at 08:00) still reminds on a later day, and
 * the reminder for an instalment due in 3 days goes out once, 3 days ahead. <b>Missed:</b> an instalment that is
 * missed and fell due in the last {@value #MISSED_WINDOW_DAYS} days — the day after, normally. Both by every active
 * template of {@code RD_INSTALMENT_DUE} / {@code RD_INSTALMENT_MISSED} (email and SMS), once each: the dedup key
 * is the account, the due date, the kind and the channel. Instalment 1 is paid at activation, so reminders start
 * with instalment 2. Amounts are what is left to pay on the instalment.
 *
 * <p>One run at a time: the run holds a Postgres advisory lock on a connection of its own (two backend pods both
 * fire at 08:00). Messages are sent outside any transaction — the deposits are read in short read-only
 * transactions, one each.
 */
@Service
@Slf4j
public class InstalmentReminderService {

    public static final String EVENT_DUE = "RD_INSTALMENT_DUE";
    public static final String EVENT_MISSED = "RD_INSTALMENT_MISSED";
    static final int MISSED_WINDOW_DAYS = 3;
    private static final String LOCK = "SELECT pg_try_advisory_lock(hashtext('instalment-reminders'))";
    private static final String UNLOCK = "SELECT pg_advisory_unlock(hashtext('instalment-reminders'))";
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    private final DepositAccountTermRepository terms;
    private final RecurringDeposits recurringDeposits;
    private final NotificationDispatchService dispatch;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate readOnly;

    public InstalmentReminderService(DepositAccountTermRepository terms, RecurringDeposits recurringDeposits,
                                     NotificationDispatchService dispatch, JdbcTemplate jdbc,
                                     PlatformTransactionManager transactionManager) {
        this.terms = terms;
        this.recurringDeposits = recurringDeposits;
        this.dispatch = dispatch;
        this.jdbc = jdbc;
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
    }

    /** What a run did; the message counts are per channel. */
    public record RunResult(LocalDate date, int depositsChecked, int instalmentsDue, int instalmentsMissed,
                            int sent, int failed, int skipped, int alreadySent) { }

    /** {@code 409 REMINDERS_RUNNING} when another run holds the lock. */
    public RunResult run(LocalDate today) {
        RunResult result = jdbc.execute((ConnectionCallback<RunResult>) con -> {
            try (PreparedStatement ps = con.prepareStatement(LOCK); ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || !rs.getBoolean(1)) return null;
            }
            try {
                return remind(today);
            } finally {
                try (PreparedStatement ps = con.prepareStatement(UNLOCK)) {
                    ps.execute();
                }
            }
        });
        if (result == null) {
            throw CbaException.conflict("REMINDERS_RUNNING", "Instalment reminders are already being sent");
        }
        return result;
    }

    private RunResult remind(LocalDate today) {
        List<UUID> ids = Objects.requireNonNullElse(readOnly.execute(s -> terms.findIdsForInstalmentReminders()), List.of());
        int due = 0;
        int missed = 0;
        NotificationDispatchService.Result sent = NotificationDispatchService.Result.none();
        for (UUID id : ids) {
            List<NotificationDispatchService.Message> messages;
            try {
                messages = Objects.requireNonNullElse(readOnly.execute(s -> messagesFor(id, today)), List.of());
            } catch (RuntimeException e) {
                log.warn("Instalment reminders: deposit term {} skipped: {}", id, e.getClass().getSimpleName());
                continue;
            }
            for (NotificationDispatchService.Message m : messages) {
                if (EVENT_DUE.equals(m.eventType())) due++; else missed++;
                sent = sent.add(dispatch.send(m));
            }
        }
        log.info("Instalment reminders {}: {} deposits, {} due, {} missed, {} sent, {} failed, {} skipped, {} already sent",
                today, ids.size(), due, missed, sent.sent(), sent.failed(), sent.skipped(), sent.alreadySent());
        return new RunResult(today, ids.size(), due, missed, sent.sent(), sent.failed(), sent.skipped(),
                sent.alreadySent());
    }

    /** The messages one deposit gets today; read inside a read-only transaction. */
    List<NotificationDispatchService.Message> messagesFor(UUID termId, LocalDate today) {
        DepositAccountTerm term = terms.findById(termId).orElseThrow();
        Account account = term.getAccount();
        Integer days = account.getProduct().getInstalmentReminderDays();
        if (days == null || term.getStartDate() == null) return List.of();
        RecurringDeposits.Schedule schedule = recurringDeposits.schedule(term, today);
        List<NotificationDispatchService.Message> messages = new ArrayList<>();
        for (RecurringDeposits.Instalment i : schedule.instalments()) {
            String event = switch (i.status()) {
                case UPCOMING, PARTLY_PAID, DUE ->
                        !i.dueDate().isBefore(today) && !i.dueDate().isAfter(today.plusDays(days)) ? EVENT_DUE : null;
                case MISSED -> i.dueDate().isBefore(today)
                        && !i.dueDate().isBefore(today.minusDays(MISSED_WINDOW_DAYS)) ? EVENT_MISSED : null;
                case PAID -> null;
            };
            if (event == null) continue;
            BigDecimal left = i.amount().subtract(i.paid());
            Map<String, String> values = Map.of(
                    "accountNumber", account.getAccountNumber(),
                    "accountType", account.getAccountType().name(),
                    "amount", amount(left, account.getCurrencyCode()),
                    "currency", account.getCurrencyCode(),
                    "dueDate", DAY.format(i.dueDate()),
                    "instalmentNumber", String.valueOf(i.number()));
            String kind = EVENT_DUE.equals(event) ? "DUE" : "MISSED";
            messages.add(new NotificationDispatchService.Message(event, account.getCustomer().getId(), account.getId(),
                    values, "RD|" + account.getId() + "|" + i.dueDate() + "|" + kind));
        }
        return messages;
    }

    /** 50,000.00 — grouped, in the currency's minor-unit digits. */
    static String amount(BigDecimal value, String currency) {
        int digits = Math.max(Currency.getInstance(currency).getDefaultFractionDigits(), 0);
        NumberFormat f = NumberFormat.getNumberInstance(Locale.ENGLISH);
        f.setMinimumFractionDigits(digits);
        f.setMaximumFractionDigits(digits);
        return f.format(value);
    }
}
