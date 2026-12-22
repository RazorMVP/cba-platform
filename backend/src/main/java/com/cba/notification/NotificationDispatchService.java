package com.cba.notification;

import com.cba.customer.Customer;
import com.cba.customer.CustomerRepository;
import com.cba.notification.sms.SmsProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Sends a customer message from the active templates of an event, by email and SMS (deposit open items N2a).
 *
 * <p>For each template: skip it if the same message was already sent or skipped ({@code dedupKey}); find the
 * customer's email or phone through {@link CustomerRepository} (the PII converter decrypts it there); render; send
 * through {@link JavaMailSender} or {@link SmsProvider}; write a {@link NotificationLog} with the recipient masked —
 * SENT, FAILED (kept without a key, so the next run tries again) or SKIPPED (no contact on file). Nothing here throws
 * for a failed send, and nothing here runs inside the caller's transaction: a mail server that is down must not
 * roll back anything, and each log row is committed on its own.
 */
@Service
@Slf4j
public class NotificationDispatchService {

    /** Values a test send fills the template with — invented, never a real customer's. */
    static final Map<String, String> SAMPLE_VALUES = Map.of(
            "customerName", "Ada Obi", "accountNumber", "001-RCD-0000001", "accountType", "RECURRING_DEPOSIT",
            "amount", "50,000.00", "currency", "NGN", "loanNumber", "001-LN-0000001",
            "dueDate", "15 Jan 2027", "instalmentNumber", "2");

    private final NotificationTemplateRepository templates;
    private final NotificationLogRepository logs;
    private final CustomerRepository customers;
    private final JavaMailSender mailSender;
    private final SmsProvider smsProvider;
    private final String from;

    public NotificationDispatchService(NotificationTemplateRepository templates, NotificationLogRepository logs,
                                       CustomerRepository customers, JavaMailSender mailSender,
                                       SmsProvider smsProvider,
                                       @Value("${app.notifications.from:noreply@cba.com}") String from) {
        this.templates = templates;
        this.logs = logs;
        this.customers = customers;
        this.mailSender = mailSender;
        this.smsProvider = smsProvider;
        this.from = from;
    }

    /** One message to one customer: the event's templates fill in {@code values}. */
    public record Message(String eventType, UUID customerId, UUID accountId, Map<String, String> values,
                          String dedupKey) { }

    /** What happened to each channel's message. */
    public record Result(int sent, int failed, int skipped, int alreadySent) {
        Result plus(NotificationLog.Status status) {
            return switch (status) {
                case SENT -> new Result(sent + 1, failed, skipped, alreadySent);
                case FAILED -> new Result(sent, failed + 1, skipped, alreadySent);
                case SKIPPED -> new Result(sent, failed, skipped + 1, alreadySent);
            };
        }

        Result repeat() { return new Result(sent, failed, skipped, alreadySent + 1); }

        public Result add(Result other) {
            return new Result(sent + other.sent, failed + other.failed, skipped + other.skipped,
                    alreadySent + other.alreadySent);
        }

        public static Result none() { return new Result(0, 0, 0, 0); }
    }

    public Result send(Message message) {
        Result result = Result.none();
        Optional<Customer> customer = Optional.empty();
        Map<String, String> values = message.values();
        boolean customerRead = false;
        for (NotificationTemplate t : templates.findByEventTypeAndActiveTrueOrderByDeliveryMethodAscNameAsc(
                message.eventType())) {
            String key = message.dedupKey() == null ? null : message.dedupKey() + "|" + t.getDeliveryMethod();
            if (key != null && logs.existsByDedupKey(key)) {
                result = result.repeat();
                continue;
            }
            if (!customerRead) {
                customer = message.customerId() == null ? Optional.empty() : customers.findById(message.customerId());
                values = withCustomerName(values, customer);
                customerRead = true;
            }
            String address = customer.map(c -> t.getDeliveryMethod() == NotificationTemplate.DeliveryMethod.EMAIL
                    ? c.getEmail() : c.getPhone()).filter(a -> !a.isBlank()).orElse(null);
            NotificationLog row = newLog(t, message.customerId(), message.accountId(), address);
            if (address == null) {
                row.setStatus(NotificationLog.Status.SKIPPED);
                row.setErrorMessage(t.getDeliveryMethod() == NotificationTemplate.DeliveryMethod.EMAIL
                        ? "No email address on file" : "No phone number on file");
            } else {
                deliver(t, address, values, row);
            }
            if (row.getStatus() != NotificationLog.Status.FAILED) row.setDedupKey(key);
            if (!save(row)) {
                result = result.repeat();
                continue;
            }
            result = result.plus(row.getStatus());
        }
        return result;
    }

    /** Sends {@code template} to {@code recipient} with invented values; the log masks the recipient. */
    public NotificationLog sendTest(NotificationTemplate template, String recipient) {
        NotificationLog row = newLog(template, null, null, recipient);
        if (recipient == null || recipient.isBlank()) {
            row.setStatus(NotificationLog.Status.SKIPPED);
            row.setErrorMessage("No recipient");
        } else {
            deliver(template, recipient.trim(), SAMPLE_VALUES, row);
        }
        return logs.save(row);
    }

    private void deliver(NotificationTemplate t, String address, Map<String, String> values, NotificationLog row) {
        String body;
        String subject;
        try {
            body = TemplateRenderer.render(t.getBody(), values);
            subject = TemplateRenderer.render(t.getSubject(), values);
        } catch (IllegalArgumentException e) {
            fail(row, e.getMessage());
            return;
        }
        if (t.getDeliveryMethod() == NotificationTemplate.DeliveryMethod.EMAIL) {
            try {
                SimpleMailMessage mail = new SimpleMailMessage();
                mail.setFrom(from);
                mail.setTo(address);
                mail.setSubject(subject == null || subject.isBlank() ? t.getName() : subject);
                mail.setText(body);
                mailSender.send(mail);
                row.setStatus(NotificationLog.Status.SENT);
            } catch (RuntimeException e) {
                // The mail exception's message can carry the address: log and store its type only.
                log.warn("Email not sent for template {}: {}", t.getId(), e.getClass().getSimpleName());
                fail(row, "Email not sent: " + e.getClass().getSimpleName());
            }
        } else {
            SmsProvider.SmsResult sms;
            try {
                sms = smsProvider.send(address, body);
            } catch (RuntimeException e) {
                log.warn("SMS not sent for template {}: {}", t.getId(), e.getClass().getSimpleName());
                fail(row, "SMS not sent: " + e.getClass().getSimpleName());
                return;
            }
            if (sms.accepted()) {
                row.setStatus(NotificationLog.Status.SENT);
            } else {
                fail(row, "SMS rejected: " + sms.errorCode());
            }
        }
    }

    /** {@code {{customerName}}} from the customer record, read here where the PII converter decrypts it. */
    private static Map<String, String> withCustomerName(Map<String, String> values, Optional<Customer> customer) {
        if (values.containsKey("customerName") || customer.isEmpty()) return values;
        Map<String, String> all = new java.util.HashMap<>(values);
        Customer c = customer.get();
        all.put("customerName", (c.getFirstName() + " " + c.getLastName()).trim());
        return all;
    }

    private static void fail(NotificationLog row, String reason) {
        row.setStatus(NotificationLog.Status.FAILED);
        row.setErrorMessage(reason);
    }

    private static NotificationLog newLog(NotificationTemplate t, UUID customerId, UUID accountId, String address) {
        NotificationLog row = new NotificationLog();
        row.setTemplateId(t.getId());
        row.setEventType(t.getEventType());
        row.setDeliveryMethod(t.getDeliveryMethod());
        row.setRecipientId(customerId);
        row.setAccountId(accountId);
        row.setRecipientRef(mask(address, t.getDeliveryMethod()));
        row.setSentAt(OffsetDateTime.now());
        return row;
    }

    /** False when another run logged the same message first (unique dedup key, V86). */
    private boolean save(NotificationLog row) {
        try {
            logs.save(row);
            return true;
        } catch (DataIntegrityViolationException e) {
            return false;
        }
    }

    /** Email as {@code a***@domain.com}, phone as {@code ****1234} — the log never holds a whole address. */
    public static String mask(String ref, NotificationTemplate.DeliveryMethod method) {
        if (ref == null) return null;
        if (method == NotificationTemplate.DeliveryMethod.EMAIL) {
            int at = ref.indexOf('@');
            return at > 1 ? ref.charAt(0) + "***" + ref.substring(at) : "***";
        }
        return ref.length() > 4 ? "****" + ref.substring(ref.length() - 4) : "****";
    }
}
