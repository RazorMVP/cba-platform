package com.cba.account.term;

import com.cba.common.exception.CbaException;
import com.cba.common.time.BankTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Sends recurring-deposit instalment reminders every morning at 08:00 bank time (deposit open items N1a) — not in
 * the 23:55 Close of Business: a reminder at midnight is a complaint. {@code app.reminders.instalment-cron} = "-"
 * switches it off; the manual run ({@link InstalmentReminderController}) still works.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class InstalmentReminderJob {

    private final InstalmentReminderService reminders;

    @Scheduled(cron = "${app.reminders.instalment-cron:0 0 8 * * *}", zone = "${app.bank.time-zone:Africa/Lagos}")
    public void run() {
        try {
            reminders.run(BankTime.today());
        } catch (CbaException e) {
            log.info("Instalment reminders not run: {}", e.getMessage()); // another pod has the lock
        }
    }
}
