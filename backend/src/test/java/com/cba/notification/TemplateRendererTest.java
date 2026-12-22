package com.cba.notification;

import com.cba.common.exception.CbaException;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TemplateRendererTest {

    @Test
    void rendersKnownPlaceholdersWithSpacesAndSpecialCharacters() {
        assertThat(TemplateRenderer.render("Dear {{ customerName }}, pay {{amount}} {{currency}}.",
                Map.of("customerName", "Adé $1 \\o/", "amount", "1,000.00", "currency", "NGN")))
                .isEqualTo("Dear Adé $1 \\o/, pay 1,000.00 NGN.");
    }

    @Test
    void missingValueFailsInsteadOfSendingAGap() {
        assertThatThrownBy(() -> TemplateRenderer.render("Due {{dueDate}}", Map.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("{{dueDate}}");
    }

    @Test
    void unknownPlaceholderRefusedOnSave() {
        assertThatThrownBy(() -> TemplateRenderer.requireKnown("Hi {{customerName}}", "{{amout}} on {{dueDate}}"))
                .isInstanceOf(CbaException.class).hasMessageStartingWith("Unknown placeholder {{amout}}. Placeholders:");
        TemplateRenderer.requireKnown(null, "Instalment {{instalmentNumber}} of {{amount}}");
    }

    @Test
    void maskKeepsNoWholeAddress() {
        assertThat(NotificationDispatchService.mask("ada@example.com", NotificationTemplate.DeliveryMethod.EMAIL))
                .isEqualTo("a***@example.com");
        assertThat(NotificationDispatchService.mask("+2348030000001", NotificationTemplate.DeliveryMethod.SMS))
                .isEqualTo("****0001");
    }
}
