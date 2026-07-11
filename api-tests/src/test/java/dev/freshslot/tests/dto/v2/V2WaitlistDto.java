package dev.freshslot.tests.dto.v2;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Waitlist entry view (TECH-SPEC §2.8): {@code position} is present only while
 * ACTIVE; {@code holdId} appears once the entry is PROMOTED.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record V2WaitlistDto(
        String waitlistId,
        String windowId,
        String storeId,
        String date,
        String serviceType,
        String serviceCode,
        String customerId,
        String status,
        Integer position,
        String joinedAt,
        String holdId) {
}
