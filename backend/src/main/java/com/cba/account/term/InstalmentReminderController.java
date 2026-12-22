package com.cba.account.term;

import com.cba.common.exception.CbaException;
import com.cba.common.response.ApiResponse;
import com.cba.common.time.BankTime;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/** Runs the instalment reminders now (deposit open items N1a): after an outage, or to send a missed day's. */
@RestController
@RequiredArgsConstructor
@Tag(name = "Notifications", description = "Notification template management and delivery history")
public class InstalmentReminderController {

    private final InstalmentReminderService reminders;

    @PostMapping("/api/v1/notifications/instalment-reminders/run")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Send recurring-deposit instalment reminders now",
            description = "Reminds of every instalment falling due between the date and the product's reminder days, "
                    + "and of every instalment missed in the 3 days before it, by the active RD_INSTALMENT_DUE / "
                    + "RD_INSTALMENT_MISSED templates. A message already sent or skipped is never sent again, so a "
                    + "rerun is safe. date defaults to today and can't be in the future. 409 REMINDERS_RUNNING while "
                    + "another run is sending.")
    public ResponseEntity<ApiResponse<InstalmentReminderService.RunResult>> run(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        LocalDate today = BankTime.today();
        if (date != null && date.isAfter(today)) {
            throw CbaException.badRequest("INVALID_DATE", "Reminders can't be sent for a day that hasn't come");
        }
        return ResponseEntity.ok(ApiResponse.ok(reminders.run(date == null ? today : date)));
    }
}
