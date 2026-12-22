package com.cba.group.dto;

import java.time.LocalDate;
import java.util.UUID;

/**
 * A group's member (restyle 3a-4a): who, which group, since when. The name comes from the customer record read
 * through {@code CustomerRepository} (decrypted there); no other personal data is returned.
 */
public record GroupMemberResponse(
        UUID customerId,
        String customerNumber,
        String customerName,
        UUID groupId,
        String groupName,
        LocalDate joinedDate
) {}
