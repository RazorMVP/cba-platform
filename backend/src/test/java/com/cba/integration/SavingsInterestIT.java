package com.cba.integration;

import com.cba.account.AccountService;
import com.cba.account.AccountStatus;
import com.cba.cob.CobJobDefinition;
import com.cba.common.exception.CbaException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Savings interest (plan {@code docs/plans/2026-12-21-deposit-open-items.md}, item 1, W1a–W5a) against PostgreSQL and
 * the real {@code interestAccrualJob}. The demo USD savings product pays 2.5 % on an ACTUAL basis, credited monthly;
 * 2026 has 365 days, so 36,500.00 earns exactly 2.5000 a night. Withholding tax is the seeded 10 %.
 *
 * <p>Until W the job credited each night's interest to the balance, gross, and took no tax.
 */
@DisplayName("Savings interest — accrued nightly, credited at period end net of withholding tax")
class SavingsInterestIT extends AbstractIntegrationTest {

    static final UUID USD_SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");
    /** The demo product at 2.5 % with no minimum balance, so an account can be emptied and closed. */
    static final UUID NO_FLOOR_PRODUCT = UUID.fromString("5a000000-0000-0000-0000-00000000005a");

    @Autowired JdbcTemplate jdbc;
    @Autowired JobLauncher jobLauncher;
    @Autowired AccountService accountService;
    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired @Qualifier("interestAccrualBatchJob") Job interestJob;

    @Test
    @DisplayName("mid-month: the night's interest is owed on 2003, not credited; a rerun posts nothing")
    void accruesWithoutCrediting() throws Exception {
        UUID account = savings("36500.00", false, "ACTIVE");

        run(LocalDate.of(2026, 11, 16));
        run(LocalDate.of(2026, 11, 16));

        assertThat(balance(account)).isEqualByComparingTo("36500.00");
        assertThat(accrued(account)).isEqualByComparingTo("2.5000");
        assertThat(glNet(account, "2003")).as("owed to the customer").isEqualByComparingTo("-2.5000");
        assertThat(glNet(account, "5002")).as("the bank's expense of the night").isEqualByComparingTo("2.5000");
        assertThat(txCount(account, "INTEREST_CREDIT")).isZero();
        assertThat(unbalancedJournals(account)).isZero();
    }

    @Test
    @DisplayName("month end: a month's interest credited gross in whole cents, 10 % withheld to 2600, the fraction carried")
    void creditsAtMonthEndNetOfTax() throws Exception {
        // 10,000 at 2.5 % for the 30 nights of November: 20.547945… → 20.5479 accrued, 20.54 credited, 0.0079 carried.
        UUID account = savings("10000.00", false, "ACTIVE");
        accruedThrough(account, LocalDate.of(2026, 10, 31));

        run(LocalDate.of(2026, 11, 30));

        assertThat(txAmount(account, "INTEREST_CREDIT")).isEqualByComparingTo("20.54");
        assertThat(txAmount(account, "WITHHOLDING_TAX")).as("10 % of 20.54, to the cent").isEqualByComparingTo("2.05");
        assertThat(balance(account)).isEqualByComparingTo("10018.49");
        assertThat(accrued(account)).as("below a cent, kept for December").isEqualByComparingTo("0.0079");
        assertThat(glNet(account, "2003")).as("only the carried fraction is still owed").isEqualByComparingTo("-0.0079");
        assertThat(glNet(account, "2600")).as("tax owed to the revenue service").isEqualByComparingTo("-2.05");
        assertThat(unbalancedJournals(account)).isZero();

        run(LocalDate.of(2026, 11, 30));
        assertThat(txCount(account, "INTEREST_CREDIT")).as("a rerun credits nothing twice").isEqualTo(1);
    }

    @Test
    @DisplayName("an exempt customer is credited gross; a dormant account still accrues and is credited (W3a)")
    void exemptAndDormant() throws Exception {
        UUID exempt = savings("36500.00", true, "ACTIVE");
        UUID dormant = savings("36500.00", false, "DORMANT");
        accruedThrough(exempt, LocalDate.of(2026, 11, 29));
        accruedThrough(dormant, LocalDate.of(2026, 11, 29));

        run(LocalDate.of(2026, 11, 30));

        assertThat(txAmount(exempt, "INTEREST_CREDIT")).isEqualByComparingTo("2.50");
        assertThat(txCount(exempt, "WITHHOLDING_TAX")).isZero();
        assertThat(balance(exempt)).isEqualByComparingTo("36502.50");
        assertThat(balance(dormant)).as("2.50 − 0.25 tax").isEqualByComparingTo("36502.25");
        assertThat(jdbc.queryForObject("SELECT last_transaction_date FROM accounts WHERE id = ?", LocalDate.class, dormant))
                .as("interest is the bank's entry: it does not wake a dormant account").isNull();
    }

    @Test
    @DisplayName("postInterest credits what has accrued so far; closing waits until it is credited and paid out")
    void postInterestThenClose() throws Exception {
        UUID account = savings("36500.00", false, "ACTIVE", noFloorProduct());
        accruedThrough(account, LocalDate.of(2026, 11, 13));
        run(LocalDate.of(2026, 11, 17));
        assertThat(accrued(account)).as("four nights").isEqualByComparingTo("10.0000");

        JsonNode preview = data(rest.getForEntity("/api/v1/accounts/{id}/interest/calculate", String.class, account));
        assertThat(preview.get("creditableInterest").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(preview.get("withholdingTax").decimalValue()).isEqualByComparingTo("1.00");
        assertThat(preview.get("netInterest").decimalValue()).isEqualByComparingTo("9.00");
        assertThat(preview.get("postingPeriod").asText()).isEqualTo("MONTHLY");

        accountService.withdraw(account, new BigDecimal("36500.00"), "emptied", "savings-interest-it");
        assertThat(error(() -> accountService.updateStatus(account, AccountStatus.CLOSED)))
                .isEqualTo("ACCOUNT_INTEREST_NOT_CREDITED");

        ResponseEntity<String> posted = rest.postForEntity("/api/v1/accounts/{id}?command=postInterest", null,
                String.class, account);
        assertThat(posted.getStatusCode().value()).isEqualTo(200);
        assertThat(balance(account)).isEqualByComparingTo("9.00");
        assertThat(accrued(account)).isEqualByComparingTo("0");
        assertThat(rest.postForEntity("/api/v1/accounts/{id}?command=postInterest", null, String.class, account)
                .getStatusCode().value()).as("nothing more to credit").isEqualTo(400);

        accountService.withdraw(account, new BigDecimal("9.00"), "interest paid out", "savings-interest-it");
        assertThat(accountService.updateStatus(account, AccountStatus.CLOSED).status()).isEqualTo(AccountStatus.CLOSED);
        assertThat(glNet(account, "2003")).isEqualByComparingTo("0");
        assertThat(unbalancedJournals(account)).isZero();
    }

    @Test
    @DisplayName("closing releases interest below a cent, which can never be credited")
    void closeReleasesRemainder() throws Exception {
        // 10.00 at 2.5 % for one night: 0.000684… → 0.0007, below a cent.
        UUID account = savings("10.00", false, "ACTIVE", noFloorProduct());
        run(LocalDate.of(2026, 11, 16));
        assertThat(accrued(account)).isEqualByComparingTo("0.0007");
        accountService.withdraw(account, new BigDecimal("10.00"), "emptied", "savings-interest-it");

        accountService.updateStatus(account, AccountStatus.CLOSED);

        assertThat(accrued(account)).isEqualByComparingTo("0");
        assertThat(glNet(account, "2003")).as("accrued, then released").isEqualByComparingTo("0");
        assertThat(unbalancedJournals(account)).isZero();
    }

    @Test
    @DisplayName("the account response shows what is owed and when it is next credited")
    void responseShowsAccrued() throws Exception {
        UUID account = savings("36500.00", false, "ACTIVE");
        run(LocalDate.of(2026, 11, 16));

        JsonNode savingsInterest = data(rest.getForEntity("/api/v1/accounts/{id}", String.class, account))
                .get("savingsInterest");
        assertThat(savingsInterest.get("interestAccrued").decimalValue()).isEqualByComparingTo("2.5000");
        assertThat(savingsInterest.get("interestAccruedThrough").asText()).isEqualTo("2026-11-16");
        assertThat(savingsInterest.get("postingPeriod").asText()).isEqualTo("MONTHLY");
        assertThat(savingsInterest.hasNonNull("nextPostingDate")).isTrue();
    }

    void run(LocalDate businessDate) throws Exception {
        assertThat(jobLauncher.run(interestJob, CobJobDefinition.parameters(businessDate)).getStatus())
                .isEqualTo(BatchStatus.COMPLETED);
    }

    UUID savings(String balance, boolean exempt, String status) {
        return savings(balance, exempt, status, USD_SAVINGS_PRODUCT);
    }

    UUID noFloorProduct() {
        jdbc.update("""
                INSERT INTO deposit_products (id, name, short_name, description, account_type, currency_code,
                                              minimum_balance, interest_rate, interest_compounding)
                VALUES (?, 'Savings without a floor', 'SINF', 'savings-interest-it', 'SAVINGS', 'USD', 0, 2.50, 'MONTHLY')
                ON CONFLICT (id) DO NOTHING""", NO_FLOOR_PRODUCT);
        return NO_FLOOR_PRODUCT;
    }

    UUID savings(String balance, boolean exempt, String status, UUID product) {
        UUID customer = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted,
                                       email_encrypted, phone_encrypted, date_of_birth, kyc_status,
                                       withholding_tax_exempt, created_by)
                VALUES (?, ?, 'DEMO_ENC:Savings', 'DEMO_ENC:Interest', 'DEMO_ENC:si@example.com',
                        'DEMO_ENC:+234 000 000 0006', DATE '1990-01-01', 'ACTIVE', ?, 'savings-interest-it')""",
                customer, "SI-" + customer.toString().substring(0, 8), exempt);
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', ?, ?, 'USD', DATE '2025-01-01', 'savings-interest-it')""",
                id, "SI-SAV-" + id.toString().substring(0, 6), customer, product, status,
                new BigDecimal(balance));
        return id;
    }

    void accruedThrough(UUID account, LocalDate date) {
        jdbc.update("UPDATE accounts SET interest_accrued_through = ? WHERE id = ?", date, account);
    }

    BigDecimal balance(UUID account) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class, account);
    }

    BigDecimal accrued(UUID account) {
        return jdbc.queryForObject("SELECT interest_accrued FROM accounts WHERE id = ?", BigDecimal.class, account);
    }

    BigDecimal txAmount(UUID account, String type) {
        return jdbc.queryForObject("SELECT SUM(amount) FROM transactions WHERE account_id = ? AND transaction_type = ?",
                BigDecimal.class, account, type);
    }

    int txCount(UUID account, String type) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE account_id = ? AND transaction_type = ?",
                Integer.class, account, type);
    }

    /** Debits minus credits on {@code glCode} for journals recorded against {@code account}. */
    BigDecimal glNet(UUID account, String glCode) {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(CASE WHEN je.entry_type = 'DEBIT' THEN je.amount ELSE -je.amount END), 0)
                FROM journal_entries je JOIN gl_accounts g ON g.id = je.gl_account_id
                WHERE je.entity_id = ? AND g.gl_code = ?""", BigDecimal.class, account, glCode);
    }

    int unbalancedJournals(UUID account) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM (
                    SELECT transaction_id FROM journal_entries WHERE entity_id = ? GROUP BY transaction_id
                    HAVING SUM(CASE WHEN entry_type = 'DEBIT' THEN amount ELSE -amount END) <> 0) unbalanced""",
                Integer.class, account);
    }

    JsonNode data(ResponseEntity<String> response) throws Exception {
        assertThat(response.getStatusCode().value()).as(response.getBody()).isEqualTo(200);
        return json.readTree(response.getBody()).get("data");
    }

    static String error(Runnable call) {
        try {
            call.run();
            return null;
        } catch (CbaException e) {
            return e.getErrorCode();
        }
    }
}
