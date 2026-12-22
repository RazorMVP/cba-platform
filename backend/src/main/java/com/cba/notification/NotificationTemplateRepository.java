package com.cba.notification;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface NotificationTemplateRepository extends JpaRepository<NotificationTemplate, UUID> {
    List<NotificationTemplate> findByActiveTrue();
    /** Active templates for an event, one per channel normally; ordered so the choice is stable. */
    List<NotificationTemplate> findByEventTypeAndActiveTrueOrderByDeliveryMethodAscNameAsc(String eventType);
    Optional<NotificationTemplate> findByEventTypeAndDeliveryMethod(
            String eventType, NotificationTemplate.DeliveryMethod method);
}
