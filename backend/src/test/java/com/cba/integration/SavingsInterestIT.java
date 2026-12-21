package com.cba.integration;

import com.cba.cob.CobJobDefinition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Savings interest (plan {@code docs/plans/2026-12-21-deposit-open-items.md}, item 1). Commit A pins what main does:
 * the nightly job credits a day's interest straight to the balance, on any date, and takes no withholding tax.
 */
@DisplayName("Savings interest — today's behaviour")
class SavingsInterestIT extends AbstractIntegrationTest {

    static final UUID USD_SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");

    @Autowired JdbcTemplate jdbc;
    @Autowired JobLauncher jobLauncher;
    @Autowired @Qualifier("interestAccrualBatchJob") Job interestJob;

    @Test
    @DisplayName("main: a month-end night credits one day's interest gross, with no withholding tax")
    void creditsNightlyWithoutTax() throws Exception {
        UUID account = savings("36500.00");

        assertThat(jobLauncher.run(interestJob, CobJobDefinition.parameters(LocalDate.of(2026, 11, 30)))
                .getStatus()).isEqualTo(BatchStatus.COMPLETED);

        assertThat(balance(account)).as("36,500 at 2.5 % for one night").isEqualByComparingTo("36502.50");
        assertThat(txCount(account, "INTEREST_CREDIT")).isEqualTo(1);
        assertThat(txCount(account, "WITHHOLDING_TAX")).isZero();
    }

    UUID savings(String balance) {
        UUID customer = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted,
                                       email_encrypted, phone_encrypted, date_of_birth, kyc_status, created_by)
                VALUES (?, ?, 'DEMO_ENC:Savings', 'DEMO_ENC:Interest', 'DEMO_ENC:si@example.com',
                        'DEMO_ENC:+234 000 000 0006', DATE '1990-01-01', 'ACTIVE', 'savings-interest-it')""",
                customer, "SI-" + customer.toString().substring(0, 8));
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', ?, 'USD', DATE '2025-01-01', 'savings-interest-it')""",
                id, "SI-SAV-" + id.toString().substring(0, 6), customer, USD_SAVINGS_PRODUCT, new BigDecimal(balance));
        return id;
    }

    BigDecimal balance(UUID account) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class, account);
    }

    int txCount(UUID account, String type) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE account_id = ? AND transaction_type = ?",
                Integer.class, account, type);
    }
}
