package com.cba.integration;

import com.cba.common.time.BankTime;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

/**
 * Deposit open items N (plan docs/plans/2026-12-21-deposit-open-items.md, N1a–N2a): a recurring deposit's customer is
 * reminded of an instalment before it falls due and the day after it is missed, by email and SMS, once each.
 * Each test reads only its own deposit's log rows — other tests' deposits share the demo product.
 */
class InstalmentReminderIT extends AbstractIntegrationTest {

    static final UUID RD_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000009");
    static final UUID USD_SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");
    static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    static final String RUN = "/api/v1/notifications/instalment-reminders/run";

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean JavaMailSenderImpl mail; // the implementation: the mail health check looks for it

    @AfterEach
    void restore() {
        BankTime.useSystemClock();
    }

    @Test
    @DisplayName("three days before instalment 2 falls due: one email and one SMS; a rerun and the next day send nothing more")
    void dueReminder() throws Exception {
        UUID rd = runningPlan(customer("+234 803 000 0001"));
        LocalDate due = BankTime.today().plusMonths(1);

        at(due.minusDays(3));
        JsonNode result = run();
        assertThat(result.get("date").asText()).isEqualTo(due.minusDays(3).toString());
        assertThat(logs(rd)).containsExactlyInAnyOrder("RD_INSTALMENT_DUE EMAIL SENT", "RD_INSTALMENT_DUE SMS SENT");

        ArgumentCaptor<SimpleMailMessage> sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail, atLeastOnce()).send(sent.capture());
        SimpleMailMessage email = sent.getAllValues().stream()
                .filter(m -> m.getText().contains(accountNumber(rd))).findFirst().orElseThrow();
        assertThat(email.getTo()).containsExactly("rd-reminder@example.com");
        assertThat(email.getSubject()).isEqualTo("Your recurring deposit instalment is due on " + DAY.format(due));
        assertThat(email.getText()).startsWith("Dear Reminder Customer, instalment 2 of 100.00 USD on your recurring deposit "
                + accountNumber(rd) + " falls due on " + DAY.format(due) + ".");
        assertThat(email.getText()).doesNotContain("{{");

        run();
        at(due.minusDays(2));
        run();
        assertThat(logs(rd)).as("sent once").hasSize(2);
        assertThat(jdbc.queryForList("SELECT recipient_ref FROM notification_logs WHERE account_id = ? ORDER BY delivery_method",
                String.class, rd)).containsExactly("r***@example.com", "****0001");
    }

    @Test
    @DisplayName("an instalment paid ahead gets no reminder")
    void paidAhead() throws Exception {
        UUID customer = customer("+234 803 000 0002");
        UUID funding = savings(customer);
        UUID rd = runningPlan(customer, funding);
        command(rd, "payInstalment", body("fundingAccountId", funding));

        at(BankTime.today().plusMonths(1).minusDays(3));
        run();
        assertThat(logs(rd)).isEmpty();
    }

    @Test
    @DisplayName("the day after an unpaid instalment: one MISSED email and SMS; a week later nothing is sent for it")
    void missed() throws Exception {
        UUID rd = runningPlan(customer("+234 803 000 0003"));
        LocalDate due = BankTime.today().plusMonths(1);

        at(due.plusDays(1));
        run();
        assertThat(logs(rd)).containsExactlyInAnyOrder("RD_INSTALMENT_MISSED EMAIL SENT", "RD_INSTALMENT_MISSED SMS SENT");

        UUID late = runningPlan(customer("+234 803 000 0004"));
        at(due.plusDays(7));
        run();
        assertThat(logs(late)).as("missed more than 3 days ago: outside the window").isEmpty();
    }

    @Test
    @DisplayName("no phone on file: the SMS is SKIPPED, once; a failed email is tried again on the next run")
    void skippedAndFailed() throws Exception {
        UUID rd = runningPlan(customer(null));
        at(BankTime.today().plusMonths(1).minusDays(3));
        doThrow(new MailSendException("mail server down")).when(mail).send(any(SimpleMailMessage.class));
        run();
        assertThat(logs(rd)).containsExactlyInAnyOrder("RD_INSTALMENT_DUE EMAIL FAILED", "RD_INSTALMENT_DUE SMS SKIPPED");
        assertThat(jdbc.queryForObject("SELECT error_message FROM notification_logs WHERE account_id = ? AND status = 'FAILED'",
                String.class, rd)).as("the exception's own text can hold the address").isEqualTo("Email not sent: MailSendException");

        reset(mail);
        doNothing().when(mail).send(any(SimpleMailMessage.class));
        run();
        assertThat(logs(rd)).containsExactlyInAnyOrder("RD_INSTALMENT_DUE EMAIL FAILED", "RD_INSTALMENT_DUE SMS SKIPPED",
                "RD_INSTALMENT_DUE EMAIL SENT");
    }

    @Test
    @DisplayName("templates: an unknown placeholder is refused; a test send renders sample values and masks the recipient")
    void templates() throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/notifications/templates", body(
                "name", "Typo " + UUID.randomUUID(), "eventType", "RD_INSTALMENT_DUE", "deliveryMethod", "SMS",
                "body", "Dear {{custmerName}}, pay {{amount}}"));
        assertThat(r.getStatusCode().value()).isEqualTo(400);
        assertThat(error(r)).isEqualTo("UNKNOWN_PLACEHOLDER");
        assertThat(r.getBody()).contains("{{custmerName}}");

        UUID template = jdbc.queryForObject("SELECT id FROM notification_templates WHERE name = ?", UUID.class,
                "Recurring Deposit Instalment Missed — Email");
        r = send(HttpMethod.POST, "/api/v1/notifications/test", body("templateId", template, "recipientRef", "ops@example.com"));
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
        JsonNode log = json.readTree(r.getBody()).get("data");
        assertThat(log.get("status").asText()).isEqualTo("SENT");
        assertThat(log.get("recipientRef").asText()).isEqualTo("o***@example.com");
        ArgumentCaptor<SimpleMailMessage> sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail, atLeastOnce()).send(sent.capture());
        assertThat(sent.getValue().getText()).startsWith("Dear Ada Obi, instalment 2 of 50,000.00 NGN");
    }

    @Test
    @DisplayName("product: reminder days on a recurring deposit only; run date can't be in the future")
    void rules() throws Exception {
        assertThat(getJson("/api/v1/deposit-products/" + RD_PRODUCT).get("instalmentReminderDays").asInt()).isEqualTo(3);
        ResponseEntity<String> r = send(HttpMethod.POST, RUN + "?date=" + BankTime.today().plusDays(1), null);
        assertThat(r.getStatusCode().value()).isEqualTo(400);
        assertThat(error(r)).isEqualTo("INVALID_DATE");
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    JsonNode run() throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, RUN, null);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
        return json.readTree(r.getBody()).get("data");
    }

    List<String> logs(UUID account) {
        return jdbc.queryForList("""
                SELECT event_type || ' ' || delivery_method || ' ' || status FROM notification_logs
                WHERE account_id = ? ORDER BY sent_at""", String.class, account);
    }

    UUID runningPlan(UUID customer) throws Exception {
        return runningPlan(customer, savings(customer));
    }

    /** 100 a month for 12 months, activated today (instalment 1 paid). */
    UUID runningPlan(UUID customer, UUID funding) throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/accounts", body(
                "customerId", customer, "productId", RD_PRODUCT, "accountType", "RECURRING_DEPOSIT",
                "instalmentAmount", new BigDecimal("100"), "depositPeriod", 12, "depositPeriodType", "MONTHS",
                "maturityInstruction", "HOLD"));
        assertThat(r.getStatusCode().value()).as(r.getBody()).isIn(200, 201);
        UUID rd = UUID.fromString(json.readTree(r.getBody()).get("data").get("id").asText());
        command(rd, "approve", null);
        command(rd, "activate", body("fundingAccountId", funding));
        return rd;
    }

    void command(UUID account, String command, Object body) {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/accounts/" + account + "?command=" + command, body);
        assertThat(r.getStatusCode().value()).as(command + " " + r.getBody()).isEqualTo(200);
    }

    String accountNumber(UUID account) {
        return jdbc.queryForObject("SELECT account_number FROM accounts WHERE id = ?", String.class, account);
    }

    UUID customer(String phone) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted,
                                       email_encrypted, phone_encrypted, date_of_birth, kyc_status, created_by)
                VALUES (?, ?, 'DEMO_ENC:Reminder', 'DEMO_ENC:Customer', 'DEMO_ENC:rd-reminder@example.com',
                        ?, DATE '1990-01-01', 'ACTIVE', 'n-it')""",
                id, "RM-" + id.toString().substring(0, 8), phone == null ? null : "DEMO_ENC:" + phone);
        return id;
    }

    UUID savings(UUID customer) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', 10000, 'USD', DATE '2025-01-01', 'n-it')""",
                id, "RM-SAV-" + id.toString().substring(0, 6), customer, USD_SAVINGS_PRODUCT);
        return id;
    }

    JsonNode getJson(String path) throws Exception {
        ResponseEntity<String> r = send(HttpMethod.GET, path, null);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
        return json.readTree(r.getBody()).get("data");
    }

    String error(ResponseEntity<String> r) throws Exception {
        return json.readTree(r.getBody()).get("errors").get(0).get("code").asText();
    }

    ResponseEntity<String> send(HttpMethod method, String path, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(path, method, new HttpEntity<>(body, headers), String.class);
    }

    static void at(LocalDate day) {
        BankTime.useClock(Clock.fixed(day.atTime(LocalTime.NOON).atZone(BankTime.zone()).toInstant(), BankTime.zone()));
    }

    static Map<String, Object> body(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) m.put((String) pairs[i], pairs[i + 1]);
        return m;
    }
}
